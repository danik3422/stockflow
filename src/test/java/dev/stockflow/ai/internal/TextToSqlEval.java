package dev.stockflow.ai.internal;

import static java.util.concurrent.TimeUnit.SECONDS;
import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;

import java.io.IOException;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.LocalDate;
import java.time.YearMonth;
import java.time.format.TextStyle;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Random;
import java.util.UUID;
import java.util.stream.Collectors;

import dev.stockflow.TestcontainersConfiguration;
import dev.stockflow.ai.AssistantUnavailableException;
import dev.stockflow.ai.DataQuestions;
import dev.stockflow.ai.QuestionNotAnswerableException;
import dev.stockflow.inventory.Inventory;
import dev.stockflow.orders.Orders;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestInstance;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.simple.JdbcClient;

/**
 * Measures text-to-SQL accuracy against the real model: 30 questions, each with a hand-written
 * reference query. A question counts as answered correctly when the model's result holds the same
 * values as the reference result (column names, column order and extra columns do not matter).
 * <p>
 * Not part of the build: needs Ollama with the configured model. Run with {@code ./mvnw verify -Peval}.
 * Writes a report to {@code target/eval/text-to-sql.md}.
 */
@SpringBootTest
@Import(TestcontainersConfiguration.class)
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
class TextToSqlEval {

	private static final double MIN_ACCURACY = Double.parseDouble(System.getProperty("eval.min-accuracy", "0.8"));
	private static final int HISTORY_DAYS = 120;

	@Autowired
	DataQuestions questions;

	@Autowired
	ReadOnlyQueryRunner runner;

	@Autowired
	Inventory inventory;

	@Autowired
	Orders orders;

	@Autowired
	JdbcClient jdbc;

	@Autowired
	AiProperties properties;

	@Value("${spring.ai.ollama.chat.model}")
	String model;

	private record Case(String question, String referenceSql) {
	}

	private record Outcome(Case testCase, boolean correct, String sql, String note) {
	}

	@BeforeAll
	void seedShop() {
		var random = new Random(42);
		// A list, not a Map.of: the same seed must give the same data on every run.
		var products = List.of(
				new Product("PALLET-EU", "Euro pallet", 420, 100, 14),
				new Product("PALLET-IND", "Industrial pallet", 35, 40, 6),
				new Product("BOX-S", "Small carton", 900, 200, 22),
				new Product("BOX-L", "Large carton", 260, 150, 11),
				new Product("WRAP-500", "Stretch film", 75, 60, 8),
				new Product("TAPE-48", "Packing tape", 1500, 300, 30),
				new Product("LABEL-A6", "Shipping labels", 48, 50, 4),
				new Product("STRAP-PP", "Strapping band", 120, 20, 3));
		products.forEach(p -> inventory.registerProduct(p.sku(), p.name(), p.stock(), p.reorderPoint()));
		inventory.restock("TAPE-48", 500);
		inventory.restock("TAPE-48", 250);

		var today = LocalDate.now(properties.zone());
		for (var product : products) {
			int base = product.dailyDemand();
			for (int daysAgo = HISTORY_DAYS; daysAgo >= 1; daysAgo--) {
				int ordered = Math.max(0, base + random.nextInt(base + 1) - base / 2);
				int cancelled = random.nextInt(10) == 0 ? Math.min(ordered, 1 + random.nextInt(3)) : 0;
				int rejected = random.nextInt(12) == 0 ? 1 + random.nextInt(base) : 0;
				jdbc.sql("""
						INSERT INTO daily_sales (sku, day, units_ordered, units_rejected, units_cancelled, units_shipped)
						VALUES (:sku, :day, :ordered, :rejected, :cancelled, :shipped)
						""")
					.param("sku", product.sku())
					.param("day", today.minusDays(daysAgo))
					.param("ordered", ordered)
					.param("rejected", rejected)
					.param("cancelled", cancelled)
					.param("shipped", ordered - cancelled)
					.update();
			}
		}

		// Orders placed today in every status. STRAP-PP is never ordered.
		var orderable = List.of("PALLET-EU", "PALLET-IND", "BOX-S", "BOX-L", "WRAP-500", "TAPE-48", "LABEL-A6");
		for (int i = 0; i < 40; i++) {
			var lines = new HashMap<String, Integer>();
			for (int line = 0; line <= random.nextInt(3); line++) {
				lines.merge(orderable.get(random.nextInt(orderable.size())), 1 + random.nextInt(5), Integer::sum);
			}
			var order = orders.place("eval", UUID.randomUUID().toString(), lines).order();
			switch (i % 5) {
				case 0 -> orders.pay(order.id());
				case 1 -> orders.ship(orders.pay(order.id()).id());
				case 2 -> orders.cancel(order.id());
				default -> {
				}
			}
		}
		for (int i = 0; i < 3; i++) {
			orders.place("eval", UUID.randomUUID().toString(), Map.of("LABEL-A6", 1_000));
		}
		awaitAnalyticsCaughtUp();
	}

	/** Today's orders reach daily_sales through Kafka; questions "in total" include them. */
	private void awaitAnalyticsCaughtUp() {
		int expectedEvents = jdbc.sql("""
				SELECT (SELECT count(*) FROM orders) + (SELECT count(*) FROM orders WHERE status IN ('SHIPPED', 'CANCELLED'))
				""").query(Integer.class).single();
		await().atMost(60, SECONDS).until(() -> jdbc.sql("SELECT count(*) FROM analytics_processed_event")
			.query(Integer.class)
			.single() == expectedEvents);
	}

	private record Product(String sku, String name, int stock, int reorderPoint, int dailyDemand) {
	}

	@Test
	void accuracy() throws IOException {
		var outcomes = cases().stream().map(this::evaluate).toList();

		long correct = outcomes.stream().filter(Outcome::correct).count();
		double accuracy = (double) correct / outcomes.size();
		writeReport(outcomes, accuracy);
		assertThat(accuracy).as("text-to-SQL accuracy, see target/eval/text-to-sql.md").isGreaterThanOrEqualTo(MIN_ACCURACY);
	}

	private Outcome evaluate(Case testCase) {
		var reference = runner.run(testCase.referenceSql());
		assertThat(reference.rows()).as("reference result for: " + testCase.question())
			.isNotEmpty()
			.allSatisfy(row -> assertThat(row).doesNotContainNull());
		try {
			var answer = questions.ask(testCase.question());
			var correct = sameValues(answer.rows(), reference.rows());
			return new Outcome(testCase, correct, answer.sql(), correct ? "" : "got " + preview(answer.rows())
					+ ", expected " + preview(reference.rows()));
		}
		catch (QuestionNotAnswerableException e) {
			return new Outcome(testCase, false, null, "not answerable (see ai_question audit)");
		}
		catch (AssistantUnavailableException e) {
			throw new IllegalStateException("Ollama is not reachable; start it and pull the model first", e);
		}
	}

	/**
	 * Same number of rows, and the rows can be paired so that every answer row contains all values
	 * of its reference row. Tolerates different column names, column order and extra columns (a name
	 * next to a SKU). Row order is not compared: "top 3" is judged as a set.
	 */
	static boolean sameValues(List<List<Object>> actual, List<List<Object>> expected) {
		if (actual.size() != expected.size()) {
			return false;
		}
		var candidates = actual.stream().map(TextToSqlEval::normalize).toList();
		var wanted = expected.stream().map(TextToSqlEval::normalize).toList();
		return pair(wanted, 0, candidates, new boolean[candidates.size()]);
	}

	/** Backtracking, so an early greedy match cannot block a later row; results are tiny. */
	private static boolean pair(List<List<String>> wanted, int next, List<List<String>> candidates, boolean[] used) {
		if (next == wanted.size()) {
			return true;
		}
		for (int i = 0; i < candidates.size(); i++) {
			if (!used[i] && containsAll(candidates.get(i), wanted.get(next))) {
				used[i] = true;
				if (pair(wanted, next + 1, candidates, used)) {
					return true;
				}
				used[i] = false;
			}
		}
		return false;
	}

	private static boolean containsAll(List<String> candidate, List<String> wanted) {
		var remaining = new ArrayList<>(candidate);
		return wanted.stream().allMatch(remaining::remove);
	}

	private static List<String> normalize(List<Object> row) {
		return row.stream().map(TextToSqlEval::normalize).toList();
	}

	/** Numbers compare to two decimal places, so 14.04 and 14 differ but 13.80 and 13.8 match. */
	private static String normalize(Object value) {
		if (value instanceof Number number && Double.isFinite(number.doubleValue())) {
			return new BigDecimal(number.toString()).setScale(2, RoundingMode.HALF_UP).stripTrailingZeros().toPlainString();
		}
		return String.valueOf(value).strip();
	}

	private static String preview(List<List<Object>> rows) {
		return rows.stream().limit(3).map(Object::toString).collect(Collectors.joining(" ")) + (rows.size() > 3 ? " …" : "");
	}

	private void writeReport(List<Outcome> outcomes, double accuracy) throws IOException {
		var report = new StringBuilder("# Text-to-SQL evaluation\n\n");
		report.append("Model: `").append(model).append("`  \n");
		report.append("Accuracy: **%d / %d (%.0f%%)**\n\n".formatted(outcomes.stream().filter(Outcome::correct).count(),
				outcomes.size(), accuracy * 100));
		report.append("| | Question | Generated SQL | Note |\n| --- | --- | --- | --- |\n");
		for (var outcome : outcomes) {
			report.append("| %s | %s | `%s` | %s |\n".formatted(outcome.correct() ? "✅" : "❌", outcome.testCase().question(),
					outcome.sql() == null ? "" : outcome.sql().replaceAll("\\s+", " ").replace("|", "\\|"),
					outcome.note().replace("|", "\\|")));
		}
		var file = Path.of("target", "eval", "text-to-sql.md");
		Files.createDirectories(file.getParent());
		Files.writeString(file, report);
		System.out.println(report);
	}

	private List<Case> cases() {
		var lastMonth = YearMonth.now(properties.zone()).minusMonths(1);
		var monthName = lastMonth.getMonth().getDisplayName(TextStyle.FULL, Locale.ENGLISH) + " " + lastMonth.getYear();
		var from = lastMonth.atDay(1);
		var to = lastMonth.atEndOfMonth();
		var inLastMonth = "s.day BETWEEN DATE '%s' AND DATE '%s'".formatted(from, to);
		return List.of(
				// stock
				new Case("How many products are there?", "SELECT count(*) FROM products"),
				new Case("Which product has the most units available?",
						"SELECT name FROM products ORDER BY available DESC LIMIT 1"),
				new Case("List the products that are at or below their reorder point.",
						"SELECT name FROM products WHERE available <= reorder_point"),
				new Case("What is the total number of units available across all products?", "SELECT sum(available) FROM products"),
				new Case("How many units of Euro pallet are reserved right now?",
						"SELECT reserved FROM products WHERE name = 'Euro pallet'"),
				new Case("Ile produktów ma mniej niż 50 sztuk dostępnych?", "SELECT count(*) FROM products WHERE available < 50"),
				new Case("Który produkt ma najwyższy punkt ponownego zamówienia?",
						"SELECT name FROM products ORDER BY reorder_point DESC LIMIT 1"),
				// orders
				new Case("How many orders are there in total?", "SELECT count(*) FROM orders"),
				new Case("How many orders were cancelled?", "SELECT count(*) FROM orders WHERE status = 'CANCELLED'"),
				new Case("How many orders are waiting for payment?", "SELECT count(*) FROM orders WHERE status = 'RESERVED'"),
				new Case("How many orders were rejected because there was not enough stock?",
						"SELECT count(*) FROM orders WHERE status = 'REJECTED'"),
				new Case("How many orders are there in each status?", "SELECT status, count(*) FROM orders GROUP BY status"),
				new Case("How many orders were cancelled at the customer's request?",
						"SELECT count(*) FROM orders WHERE status_reason = 'CUSTOMER_REQUEST'"),
				new Case("Ile zamówień zostało opłaconych lub wysłanych?",
						"SELECT count(*) FROM orders WHERE status IN ('PAID', 'SHIPPED')"),
				new Case("What is the total quantity of Small carton across all orders?",
						"SELECT sum(l.quantity) FROM order_lines l JOIN products p ON p.sku = l.sku WHERE p.name = 'Small carton'"),
				new Case("Which products have never been ordered?",
						"SELECT name FROM products WHERE sku NOT IN (SELECT sku FROM order_lines)"),
				new Case("Сколько заказов было отклонено из-за нехватки товара?",
						"SELECT count(*) FROM orders WHERE status_reason = 'INSUFFICIENT_STOCK'"),
				// sales history
				new Case("How many units were ordered in total yesterday, all products together?",
						"SELECT sum(units_ordered) FROM daily_sales WHERE day = CURRENT_DATE - 1"),
				new Case("Which product sold the most units in " + monthName + "?",
						"SELECT p.name FROM daily_sales s JOIN products p ON p.sku = s.sku WHERE " + inLastMonth
								+ " GROUP BY p.name ORDER BY sum(s.units_ordered) DESC LIMIT 1"),
				new Case("What were the top 3 products by units ordered in " + monthName + "?",
						"SELECT p.name FROM daily_sales s JOIN products p ON p.sku = s.sku WHERE " + inLastMonth
								+ " GROUP BY p.name ORDER BY sum(s.units_ordered) DESC LIMIT 3"),
				new Case("On which day in " + monthName + " were the most units ordered, all products together?",
						"SELECT s.day FROM daily_sales s WHERE " + inLastMonth + " GROUP BY s.day ORDER BY sum(s.units_ordered) DESC LIMIT 1"),
				new Case("How many units could not be sold because of missing stock in " + monthName + "?",
						"SELECT sum(s.units_rejected) FROM daily_sales s WHERE " + inLastMonth),
				new Case("What was the average number of Euro pallets ordered per day in " + monthName
						+ ", rounded to one decimal place?",
						"SELECT round(avg(s.units_ordered), 1) FROM daily_sales s JOIN products p ON p.sku = s.sku WHERE p.name = 'Euro pallet' AND "
								+ inLastMonth),
				new Case("How many units of Stretch film were cancelled in total?",
						"SELECT sum(s.units_cancelled) FROM daily_sales s JOIN products p ON p.sku = s.sku WHERE p.name = 'Stretch film'"),
				new Case("Which product had the most units rejected in total?",
						"SELECT p.name FROM daily_sales s JOIN products p ON p.sku = s.sku GROUP BY p.name ORDER BY sum(s.units_rejected) DESC LIMIT 1"),
				new Case("On how many days in " + monthName + " did Euro pallet have any rejected units?",
						"SELECT count(*) FROM daily_sales s JOIN products p ON p.sku = s.sku WHERE p.name = 'Euro pallet' AND s.units_rejected > 0 AND "
								+ inLastMonth),
				new Case("Сколько всего единиц было отгружено с %s по %s?".formatted(from, to),
						"SELECT sum(s.units_shipped) FROM daily_sales s WHERE " + inLastMonth),
				new Case("Ile sztuk Packing tape zamówiono w sumie w " + monthName + "?",
						"SELECT sum(s.units_ordered) FROM daily_sales s JOIN products p ON p.sku = s.sku WHERE p.name = 'Packing tape' AND "
								+ inLastMonth),
				// stock journal
				new Case("How many supplier deliveries (stock receipts) were recorded?",
						"SELECT count(*) FROM stock_movements WHERE type = 'RECEIVED'"),
				new Case("How many units of Packing tape were received from suppliers in total?",
						"SELECT sum(m.quantity) FROM stock_movements m JOIN products p ON p.sku = m.sku WHERE p.name = 'Packing tape' AND m.type = 'RECEIVED'"));
	}
}
