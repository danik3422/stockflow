package dev.stockflow.ai.internal;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.time.Duration;
import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.util.List;

import dev.stockflow.IntegrationTest;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * The database-side guardrails hold on their own: these queries skip the SQL guard entirely, as if
 * it had a bug, and the database still refuses. Includes the attacks from the security review.
 */
class ReadOnlyQueryRunnerIT extends IntegrationTest {

	@Autowired
	ReadOnlyQueryRunner runner;

	@Autowired
	JdbcClient jdbc;

	@Autowired
	TransactionTemplate transaction;

	@Autowired
	SchemaCatalog catalog;

	@Autowired
	AiProperties properties;

	@Test
	void everyViewTheModelSeesIsReadable() {
		for (var view : catalog.schema().viewNames()) {
			assertThat(runner.run("SELECT * FROM " + view + " LIMIT 0").rows()).as(view).isEmpty();
		}
	}

	@Test
	void callerTransactionKeepsItsRoleAndSurvivesAFailedQuery() {
		var sku = givenProduct(1);

		transaction.executeWithoutResult(status -> {
			assertThatThrownBy(() -> runner.run("SELECT * FROM public.stock_item")).isInstanceOf(QueryFailedException.class);
			runner.run("SELECT 1");

			assertThat(jdbc.sql("SELECT current_user").query(String.class).single()).isNotEqualTo(properties.reader().username());
			jdbc.sql("UPDATE stock_item SET name = 'Renamed' WHERE sku = :sku").param("sku", sku).update();
		});

		assertThat(inventory.level(sku).orElseThrow().name()).isEqualTo("Renamed");
	}

	@Test
	void readsTheAiViews() {
		var sku = givenProduct(7, 2);

		var result = runner.run("SELECT sku, available, reorder_point FROM products WHERE sku = '" + sku + "'");

		assertThat(result.columns()).containsExactly("sku", "available", "reorder_point");
		assertThat(result.rows()).containsExactly(List.of(sku, 7, 2));
		assertThat(result.truncated()).isFalse();
	}

	@Test
	void cannotReadTablesBehindTheViews() {
		for (var sql : List.of("SELECT * FROM public.stock_item", "SELECT idempotency_key FROM public.orders",
				"SELECT * FROM public.ai_question", "SELECT * FROM public.event_publication",
				"SELECT rolpassword FROM pg_authid", "SELECT pg_read_file('/etc/passwd')")) {
			assertThatThrownBy(() -> runner.run(sql)).as(sql)
				.isInstanceOf(QueryFailedException.class)
				.hasMessageContaining("permission denied");
		}
	}

	@Test
	void cannotChangeData() {
		var sku = givenProduct(5);

		assertThatThrownBy(() -> runner.run("DELETE FROM products WHERE sku = '" + sku + "' RETURNING sku"))
			.isInstanceOf(QueryFailedException.class);
		assertThatThrownBy(() -> runner.run("WITH x AS (UPDATE public.stock_item SET available = 0 RETURNING sku) SELECT * FROM x"))
			.isInstanceOf(QueryFailedException.class);

		assertThat(inventory.level(sku).orElseThrow().available()).isEqualTo(5);
	}

	@Test
	void slowQueryIsCancelledAtTheTimeout() {
		long start = System.nanoTime();

		assertThatThrownBy(() -> runner.run("SELECT pg_sleep(10)")).isInstanceOf(QueryFailedException.class)
			.hasMessageContaining("statement timeout");

		assertThat(Duration.ofNanos(System.nanoTime() - start)).isLessThan(Duration.ofSeconds(5));
	}

	@Test
	void longResultIsCutAtMaxRows() {
		var result = runner.run("SELECT generate_series(1, 1000) AS n");

		assertThat(result.rows()).hasSize(properties.maxRows());
		assertThat(result.truncated()).isTrue();
	}

	@Test
	void datesAndTimesFollowTheShopTimeZone() {
		var result = runner.run("SELECT (TIMESTAMPTZ '2026-03-11 23:30:00+00')::date AS day, "
				+ "TIMESTAMPTZ '2026-03-11 23:30:00+00' AS at");

		assertThat(result.rows()).containsExactly(List.of(LocalDate.of(2026, 3, 12),
				OffsetDateTime.parse("2026-03-12T00:30:00+01:00")));
	}

	@Test
	void runsAsItsOwnLoginWithoutPrivileges() {
		var result = runner.run(
				"SELECT session_user, current_user, rolsuper, rolconnlimit FROM pg_roles WHERE rolname = session_user");

		assertThat(result.rows())
			.containsExactly(List.of(properties.reader().username(), properties.reader().username(), false, 4));
	}

	/** The attack from the security review: undo the role, then read through dynamic SQL. */
	@Test
	void resettingTheRoleGainsNothing() {
		assertThatThrownBy(() -> runner.run("SELECT set_config('role', 'none', true) AS r, "
				+ "query_to_xml('select * from public.stock_item', true, false, '') AS leak"))
			.isInstanceOf(QueryFailedException.class)
			.hasMessageContaining("permission denied");
	}

	@Test
	void settingsChangedByAQueryDoNotSurviveIt() {
		for (int i = 0; i < properties.reader().poolSize() * 2; i++) {
			runner.run("SELECT set_config('search_path', 'public', false), set_config('statement_timeout', '1', false)");
		}

		var result = runner.run("SELECT current_setting('search_path') AS path, count(*) FROM products");

		assertThat(result.rows().getFirst().getFirst()).isEqualTo("ai");
	}

	@Test
	void hugeResultIsRefused() {
		assertThatThrownBy(() -> runner.run("SELECT repeat('x', 600000) AS a, repeat('y', 600000) AS b"))
			.isInstanceOf(QueryFailedException.class)
			.hasMessageContaining("too large");
	}

	@Test
	void dataErrorsDoNotEchoStoredValues() {
		assertThatThrownBy(() -> runner.run("SELECT 'secret-value'::int"))
			.isInstanceOf(QueryFailedException.class)
			.hasMessageNotContaining("secret-value");
	}

	@Test
	void hugeSingleValueIsRefusedBeforeItIsBuffered() {
		assertThatThrownBy(() -> runner.run("SELECT repeat('x', 20000000) AS a"))
			.isInstanceOf(QueryFailedException.class)
			.hasMessageContaining("too large");

		assertThat(runner.run("SELECT count(*) FROM products").rows()).hasSize(1);
	}

	@Test
	void advisoryLocksDoNotOutliveTheQuery() {
		for (int i = 0; i < properties.reader().poolSize() * 2; i++) {
			runner.run("SELECT pg_advisory_lock(424242), pg_advisory_lock_shared(424243)");
		}

		var held = jdbc.sql("SELECT count(*) FROM pg_locks WHERE locktype = 'advisory' AND objid IN (424242, 424243)")
			.query(Long.class)
			.single();
		assertThat(held).isZero();
	}

	@Test
	void jdbcEscapesAreNotRewrittenAfterTheGuard() {
		assertThatThrownBy(() -> runner.run("SELECT {fn char(65)} AS c")).isInstanceOf(QueryFailedException.class);
	}
}
