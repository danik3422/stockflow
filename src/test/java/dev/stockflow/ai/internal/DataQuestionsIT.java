package dev.stockflow.ai.internal;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;
import java.util.Map;
import java.util.UUID;

import dev.stockflow.IntegrationTest;
import dev.stockflow.ai.DataAnswer;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.web.client.ResourceAccessException;

/** The whole question flow over HTTP, with a scripted model. */
class DataQuestionsIT extends IntegrationTest {

	@Autowired
	JdbcClient jdbc;

	@Test
	void answersWithTheSqlTheRowsAndASummary() {
		var sku = givenProduct(7);
		var question = uniqueQuestion("How many units of " + sku + " are available?");
		model.willReply("```sql\nSELECT available FROM products WHERE sku = '" + sku + "';\n```", "There are 7 units.");

		var response = ask(question, DataAnswer.class);

		assertThat(response.getStatusCode()).isEqualTo(HttpStatus.OK);
		var answer = response.getBody();
		assertThat(answer.sql()).isEqualTo("SELECT available FROM products WHERE sku = '" + sku + "'");
		assertThat(answer.columns()).containsExactly("available");
		assertThat(answer.rows()).containsExactly(List.of(7));
		assertThat(answer.summary()).isEqualTo("There are 7 units.");
		assertThat(auditOf(question)).containsEntry("outcome", "ANSWERED").containsEntry("row_count", 1)
			.containsEntry("attempts", 1);
	}

	@Test
	void modelSeesTheSchemaButNoData() {
		var sku = givenProduct(3);
		model.willReply("SELECT count(*) FROM products", "Many.");

		ask(uniqueQuestion("How many products are there?"), DataAnswer.class);

		var sqlPrompt = model.prompts().getFirst().getSystemMessage().getText();
		assertThat(sqlPrompt).contains("products", "daily_sales", "Units that can be sold now")
			.doesNotContain(sku)
			.doesNotContain("idempotency_key", "stock_item");
	}

	@Test
	void rejectedSqlIsSentBackOnceForRepair() {
		var question = uniqueQuestion("How many products are there?");
		model.willReply("SELECT count(*) FROM stock_item", "SELECT count(*) AS products FROM products", "Some.");

		var response = ask(question, DataAnswer.class);

		assertThat(response.getStatusCode()).isEqualTo(HttpStatus.OK);
		assertThat(response.getBody().sql()).isEqualTo("SELECT count(*) AS products FROM products");
		var repairPrompt = model.prompts().get(1).getUserMessage().getText();
		assertThat(repairPrompt).contains("SELECT count(*) FROM stock_item", "is not allowed");
		assertThat(auditOf(question)).containsEntry("attempts", 2);
	}

	@Test
	void timedOutQueryCanBeRepaired() {
		// 30^6 rows in the cross join below: far more than the 1 s test timeout allows.
		for (int i = 0; i < 30; i++) {
			givenProduct(1);
		}
		model.willReply("SELECT count(*) FROM products, products p2, products p3, products p4, products p5, products p6",
				"SELECT count(*) AS products FROM products", "Some.");

		var response = ask(uniqueQuestion("How many products?"), DataAnswer.class);

		assertThat(response.getStatusCode()).isEqualTo(HttpStatus.OK);
		assertThat(model.prompts().get(1).getUserMessage().getText()).contains("statement timeout");
	}

	@Test
	void emptyReplyIsTreatedAsMissingSqlAndRepaired() {
		model.willReply("   ", "SELECT count(*) AS products FROM products", "Some.");

		assertThat(ask(uniqueQuestion("How many products?"), DataAnswer.class).getStatusCode()).isEqualTo(HttpStatus.OK);
		assertThat(model.prompts().get(1).getUserMessage().getText()).contains("No SQL was produced");
	}

	@Test
	void modelFailingDuringRepairIsUnavailableAndAudited() {
		var question = uniqueQuestion("Products?");
		model.willReply("SELECT * FROM stock_item", new ResourceAccessException("Connection refused"));

		assertProblem(ask(question, Map.class), HttpStatus.SERVICE_UNAVAILABLE);
		assertThat(auditOf(question)).containsEntry("outcome", "FAILED")
			.containsEntry("generated_sql", "SELECT * FROM stock_item");
	}

	@Test
	void longResultIsTruncatedAndTheSummarySeesOnlyTheFirstRows() {
		model.willReply("SELECT n FROM products, generate_series(1, 1000) AS n", "SELECT 1 AS n FROM order_lines", "Many.");
		// The first query uses a function outside the allowlist, so the second (allowed) one runs.

		var answer = ask(uniqueQuestion("Rows?"), DataAnswer.class).getBody();

		assertThat(answer.rows().size()).isLessThanOrEqualTo(200);
		var summaryPrompt = model.prompts().get(2).getUserMessage().getText();
		assertThat(summaryPrompt.lines().filter(line -> line.equals("1")).count()).isLessThanOrEqualTo(20);
	}

	@Test
	void givesUpWhenTheRepairIsUnsafeToo() {
		var question = uniqueQuestion("Delete everything");
		model.willReply("DELETE FROM products", "DROP TABLE products");

		var response = ask(question, Map.class);

		assertProblem(response, HttpStatus.UNPROCESSABLE_CONTENT);
		assertThat(auditOf(question)).containsEntry("outcome", "REJECTED").containsEntry("generated_sql", "DROP TABLE products");
	}

	@Test
	void givesUpWhenTheDatabaseRejectsTheQueryTwice() {
		var question = uniqueQuestion("Average price?");
		model.willReply("SELECT avg(price) FROM products", "SELECT avg(unit_price) FROM products");

		var response = ask(question, Map.class);

		assertProblem(response, HttpStatus.UNPROCESSABLE_CONTENT);
		assertThat(response.getBody().get("detail").toString()).doesNotContain("unit_price", "column");
		assertThat(auditOf(question)).containsEntry("outcome", "FAILED");
		assertThat(auditOf(question).get("detail").toString()).contains("unit_price");
	}

	@Test
	void modelDownIsServiceUnavailable() {
		var question = uniqueQuestion("Anything?");
		model.willReply(new ResourceAccessException("Connection refused"));

		var response = ask(question, Map.class);

		assertProblem(response, HttpStatus.SERVICE_UNAVAILABLE);
		assertThat(response.getHeaders().getFirst("Retry-After")).isEqualTo("10");
		assertThat(auditOf(question)).containsEntry("outcome", "FAILED");
	}

	@Test
	void missingSummaryStillReturnsTheTable() {
		model.willReply("SELECT 1 AS one FROM products LIMIT 1", new ResourceAccessException("timeout"));

		var response = ask(uniqueQuestion("One?"), DataAnswer.class);

		assertThat(response.getStatusCode()).isEqualTo(HttpStatus.OK);
		assertThat(response.getBody().summary()).isNull();
	}

	@Test
	void blankOrOverlongQuestionIsBadRequest() {
		assertProblem(ask(" ", Map.class), HttpStatus.BAD_REQUEST);
		assertProblem(ask("x".repeat(501), Map.class), HttpStatus.BAD_REQUEST);
		assertThat(model.prompts()).isEmpty();
	}

	private <T> ResponseEntity<T> ask(String question, Class<T> type) {
		return asManager.post().uri("/api/ai/questions").body(Map.of("question", question)).retrieve().toEntity(type);
	}

	private Map<String, Object> auditOf(String question) {
		return jdbc.sql("SELECT outcome, generated_sql, detail, row_count, attempts FROM ai_question WHERE question = :question")
			.param("question", question)
			.query()
			.singleRow();
	}

	private static String uniqueQuestion(String question) {
		return question + " [" + UUID.randomUUID() + "]";
	}

	private static void assertProblem(ResponseEntity<?> response, HttpStatus expected) {
		assertThat(response.getStatusCode()).isEqualTo(expected);
		assertThat(response.getHeaders().getContentType()).isEqualTo(MediaType.APPLICATION_PROBLEM_JSON);
	}
}
