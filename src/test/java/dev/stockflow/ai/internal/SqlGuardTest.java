package dev.stockflow.ai.internal;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.util.Arrays;
import java.util.List;
import java.util.Set;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

/** What generated SQL may and may not do, before it ever reaches the database. */
class SqlGuardTest {

	private static final AiSchema SCHEMA = new AiSchema("ai",
			List.of(view("products", "sku", "name", "available"), view("orders"), view("order_lines"), view("daily_sales"),
					view("stock_movements")),
			Set.of("pg_roles", "pg_class", "pg_settings", "pg_authid", "pg_user", "pg_shadow", "pg_stat_activity", "tables",
					"public", "pg_catalog", "information_schema"),
			// "name" is also a function in PostgreSQL; as a view column it must stay usable
			Set.of("json_agg", "array_agg", "row_to_json", "pg_advisory_lock", "pg_get_viewdef", "to_regclass", "upper",
					"count", "name", "pg_sleep"));

	private final SqlGuard guard = new SqlGuard();

	@ParameterizedTest
	@ValueSource(strings = {
			"SELECT sku, available FROM products ORDER BY available LIMIT 5",
			"SELECT count(*) FROM orders WHERE status = 'CANCELLED' AND created_at >= date_trunc('week', now())",
			"SELECT p.name, sum(s.units_ordered) AS units FROM daily_sales s JOIN products p ON p.sku = s.sku "
					+ "WHERE s.day >= CURRENT_DATE - INTERVAL '30 days' GROUP BY p.name ORDER BY units DESC LIMIT 5",
			"WITH weekly AS (SELECT sku, sum(units_ordered) AS units FROM daily_sales GROUP BY sku) "
					+ "SELECT sku FROM weekly WHERE units > 10",
			"SELECT EXTRACT(MONTH FROM day) AS month, round(avg(units_ordered), 1) FROM ai.daily_sales GROUP BY 1",
			"SELECT sku, rank() OVER (ORDER BY available DESC) FROM products",
			"SELECT o.id FROM orders o WHERE o.id IN (SELECT order_id FROM order_lines WHERE sku = 'A')",
			"SELECT CAST(day AS TEXT), coalesce(units_rejected, 0) FROM daily_sales;",
			"SELECT status, count(*) FILTER (WHERE status_reason IS NOT NULL) FROM orders GROUP BY status",
			"SELECT day::date, units_ordered FROM daily_sales WHERE sku IN ('A', 'B') ORDER BY day DESC LIMIT 7",
			"select * from \"products\"",
			"SELECT p.name, p.sku FROM products p ORDER BY p.name",
			"SELECT t.units FROM (SELECT sum(available) AS units FROM products) t" })
	void readOnlyQueriesOverTheViewsPass(String sql) {
		assertThat(guard.check(sql, SCHEMA)).doesNotEndWith(";");
	}

	@ParameterizedTest
	@ValueSource(strings = {
			// not a query
			"DELETE FROM products", "UPDATE products SET available = 0", "INSERT INTO orders (id) VALUES (gen_random_uuid())",
			"DROP TABLE products", "TRUNCATE daily_sales", "GRANT ALL ON products TO PUBLIC", "SET ROLE postgres",
			"COPY products TO '/tmp/x'", "CALL something()",
			// more than one statement
			"SELECT 1; DROP TABLE products", "SELECT 1; SELECT 2",
			// data-modifying CTE, SELECT INTO, row locks
			"WITH gone AS (DELETE FROM products RETURNING *) SELECT * FROM gone",
			"SELECT * INTO stolen FROM products", "SELECT * FROM products FOR UPDATE",
			// tables outside the AI views
			"SELECT * FROM stock_item", "SELECT * FROM public.orders", "SELECT idempotency_key FROM public.orders",
			"SELECT * FROM pg_catalog.pg_user", "SELECT * FROM pg_shadow", "SELECT * FROM information_schema.tables",
			"SELECT * FROM products p JOIN ai_question q ON true", "SELECT * FROM other.products",
			"SELECT (SELECT count(*) FROM event_publication) FROM products",
			// dangerous functions
			"SELECT pg_sleep(60)", "SELECT pg_read_file('/etc/passwd')", "SELECT set_config('statement_timeout', '0', true)",
			"SELECT current_setting('is_superuser')", "SELECT query_to_xml('select * from stock_item', true, true, '')",
			"SELECT dblink('host=evil', 'select 1')", "SELECT lo_import('/etc/passwd')", "SELECT pg_catalog.pg_sleep(1)",
			"SELECT sku FROM products WHERE pg_terminate_backend(1)", "SELECT * FROM generate_series(1, 1000000000)",
			"SELECT concat(name, name) FROM products", "SELECT \"pg_sleep\"(1)",
			// found in the security review: positions the table finder does not walk into
			"SELECT string_agg(name, ',' ORDER BY (SELECT rolpassword FROM pg_authid)) FROM products",
			"SELECT max(available ORDER BY set_config('role', 'none', true)) FROM products",
			"SELECT sku, sum(available) OVER (PARTITION BY (SELECT count(*) FROM pg_class)) FROM products",
			"SELECT now() AT TIME ZONE (SELECT setting FROM pg_settings LIMIT 1) FROM products",
			"WITH pg_settings AS (SELECT * FROM pg_settings) SELECT string_agg(name, ',' ORDER BY "
					+ "set_config('role', 'none', true) || set_config('search_path', query_to_xml('select 1', true, false, '')::text, true)) "
					+ "AS names, (SELECT setting FROM pg_settings WHERE name = 'search_path') FROM products",
			// ... a CTE named like a catalog table
			"WITH pg_roles AS (SELECT * FROM pg_roles) SELECT * FROM pg_roles",
			"SELECT (SELECT count(*) FROM (WITH pg_stat_activity AS (SELECT 1) SELECT 1 FROM pg_stat_activity) z), * FROM pg_stat_activity",
			// ... locks and writes nested below the top level, object lookups, recursion, odd literals
			"SELECT (SELECT sku FROM products FOR UPDATE)", "SELECT sku FROM products UNION SELECT sku FROM products FOR SHARE",
			"SELECT 'pg_authid'::regclass", "SELECT 'now'::regproc",
			"WITH RECURSIVE r(n) AS (SELECT 1 UNION ALL SELECT n + 1 FROM r) SELECT * FROM r",
			"SELECT * FROM xmltable('/a' PASSING '<a/>' COLUMNS x int)", "SELECT E'\\x41' FROM products",
			"SELECT $$x$$ FROM products",
			// found in the re-review: x.f and (x).f call f(x), out of sight of the "f(" check
			"SELECT (t0.*).json_agg FROM products t0, products t1", "SELECT (1).pg_advisory_lock",
			"SELECT p.row_to_json FROM products p", "SELECT (p.name).upper FROM products p",
			"SELECT available.\"pg_advisory_lock\" FROM products", "SELECT ('ai.orders').pg_get_viewdef",
			"SELECT ('public.stock_item').to_regclass", "SELECT t.count FROM (SELECT count(*) AS count FROM orders) t",
			// ... quoted and array forms of the object lookup types
			"SELECT 'pg_authid'::\"regclass\"", "SELECT CAST('pg_authid' AS \"regclass\")",
			"SELECT '{1260}'::_regclass::text", "SELECT 1 AS \"set\"",
			// not SQL at all
			"", "   ", "Here are the top products", "SELECT FROM WHERE" })
	void anythingElseIsRejected(String sql) {
		assertThatThrownBy(() -> guard.check(sql, SCHEMA)).isInstanceOf(UnsafeSqlException.class);
	}

	@Test
	void runsTheParsersRenderingNotTheModelsText() {
		var rendered = guard.check("SELECT   sku\n  FROM products  -- the stock\n;", SCHEMA);

		assertThat(rendered).isEqualTo("SELECT sku FROM products");
	}

	/**
	 * JSqlParser reads {@code //} as a line comment, PostgreSQL as an operator followed by a block
	 * comment. Whatever the parser made of it, the text it hands back must not carry the hidden call.
	 */
	@Test
	void commentTricksCannotSmuggleCodePastTheParser() {
		var sql = """
				SELECT 2 //* */ 1 AS x, set_config('role','none',true) AS r, query_to_xml('select 1',true,false,'') AS leak
				FROM products LIMIT 1""";

		try {
			assertThat(guard.check(sql, SCHEMA)).doesNotContain("set_config", "query_to_xml");
		}
		catch (UnsafeSqlException rejected) {
			// also fine
		}
	}

	@Test
	void rejectsOverlongSql() {
		var sql = "SELECT sku FROM products WHERE sku IN (" + "'x',".repeat(2_000) + "'y')";

		assertThatThrownBy(() -> guard.check(sql, SCHEMA)).isInstanceOf(UnsafeSqlException.class)
			.hasMessageContaining("longer than");
	}

	@Test
	void rejectionSaysWhatToFix() {
		assertThatThrownBy(() -> guard.check("SELECT * FROM stock_item", SCHEMA))
			.hasMessageContaining("stock_item")
			.hasMessageContaining("products");
	}

	private static AiSchema.View view(String name, String... columns) {
		return new AiSchema.View(name, null,
				Arrays.stream(columns).map(column -> new AiSchema.Column(column, "text", null)).toList());
	}
}
