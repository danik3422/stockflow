package dev.stockflow.ai.internal;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;

class SqlWriterTest {

	@Test
	void takesSqlOutOfAMarkdownBlock() {
		var answer = """
				Here is the query:
				```sql
				SELECT count(*) FROM orders;
				```
				It counts all orders.""";

		assertThat(SqlWriter.extractSql(answer)).isEqualTo("SELECT count(*) FROM orders;");
	}

	@Test
	void handlesAnyLanguageTagAndACutOffBlock() {
		assertThat(SqlWriter.extractSql("```postgresql\nSELECT 1\n```")).isEqualTo("SELECT 1");
		assertThat(SqlWriter.extractSql("```sql\nSELECT sku\nFROM products")).isEqualTo("SELECT sku\nFROM products");
	}

	@Test
	void keepsPlainSqlAsItIs() {
		assertThat(SqlWriter.extractSql("  SELECT 1\n")).isEqualTo("SELECT 1");
	}
}
