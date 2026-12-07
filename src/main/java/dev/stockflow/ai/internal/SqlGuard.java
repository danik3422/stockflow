package dev.stockflow.ai.internal;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Set;

import net.sf.jsqlparser.JSQLParserException;
import net.sf.jsqlparser.parser.CCJSqlParserUtil;
import net.sf.jsqlparser.schema.Table;
import net.sf.jsqlparser.statement.Statement;
import net.sf.jsqlparser.statement.select.Select;
import net.sf.jsqlparser.util.TablesNamesFinder;
import org.springframework.stereotype.Component;

/**
 * Checks generated SQL before it runs and returns the SQL that will run. Not the security boundary:
 * that is the reader login in {@link ReadOnlyQueryRunner}, which can read the AI views and nothing
 * else. The guard keeps abuse away from the database and gives the model reasons it can act on.
 * <p>
 * Three steps, each closing a gap the others leave:
 * <ol>
 * <li><b>Parse</b> (JSqlParser): exactly one SELECT; every table it finds is an AI view or a CTE.</li>
 * <li><b>Re-serialize</b>: what runs is the parser's own rendering of the query, not the model's
 * text. Where JSqlParser and PostgreSQL would read a text differently (e.g. {@code //*} is a comment
 * to one and an operator to the other), the database only ever sees what the guard checked.</li>
 * <li><b>Scan every token</b>, failing closed: any word followed by {@code (} must be an allowed
 * function or a known keyword, no token may name a system relation or schema, and words that only
 * appear in writes, locks or recursion are refused. This covers positions the parser's table finder
 * does not walk into (an aggregate's ORDER BY, OVER (...), AT TIME ZONE, array subscripts). A name
 * after a dot must not be a function unless it is a view column: PostgreSQL reads {@code x.f} and
 * {@code (x).f} as {@code f(x)}, a call without parentheses.</li>
 * </ol>
 */
@Component
class SqlGuard {

	static final int MAX_SQL_LENGTH = 4_000;

	/**
	 * Functions a reporting query needs. An allowlist, because PostgreSQL has many functions that read
	 * files, change settings, sleep or run other SQL (pg_read_file, set_config, pg_sleep,
	 * query_to_xml, dblink, ...), and a denylist would always miss one. Functions that build large
	 * strings (concat, string_agg, repeat) are left out on purpose.
	 */
	static final Set<String> ALLOWED_FUNCTIONS = Set.of(
			// aggregates
			"count", "sum", "avg", "min", "max", "stddev", "stddev_samp", "variance", "bool_or", "bool_and",
			"percentile_cont",
			// window functions
			"row_number", "rank", "dense_rank", "lag", "lead",
			// numbers
			"round", "ceil", "floor", "abs", "greatest", "least", "coalesce", "nullif",
			// text
			"lower", "upper", "length", "trim",
			// dates
			"now", "date_trunc", "date_part", "to_char", "age", "make_date");

	/** Keywords that may stand before "(", e.g. IN (...), OVER (...), CAST(... AS NUMERIC(10, 2)). */
	private static final Set<String> KEYWORDS_BEFORE_PARENTHESIS = Set.of("in", "exists", "over", "values", "as",
			"filter", "cast", "extract", "any", "all", "some", "not", "and", "or", "on", "using", "from", "join", "select",
			"where", "having", "by", "when", "then", "else", "between", "lateral", "within", "distinct", "union",
			"intersect", "except", "limit", "offset", "like", "ilike", "zone", "array", "numeric", "decimal", "varchar",
			"char", "character");

	/** Words that only appear in statements or clauses a question never needs. */
	private static final Set<String> FORBIDDEN_WORDS = Set.of("into", "insert", "update", "delete", "merge", "truncate",
			"share", "nowait", "lock", "recursive", "copy", "call", "execute", "prepare", "grant", "revoke", "create",
			"alter", "drop", "set", "reset", "listen", "notify", "vacuum", "discard");

	/** Casts to these types (or their arrays, {@code _regclass}) look up arbitrary database objects. */
	private static final Set<String> OBJECT_LOOKUP_TYPES = Set.of("regclass", "regproc", "regprocedure", "regoper",
			"regoperator", "regtype", "regrole", "regnamespace", "regconfig", "regdictionary", "regcollation");

	/** @return the SQL to run: the parser's rendering of the checked query */
	String check(String sql, AiSchema schema) {
		if (sql == null || sql.isBlank()) {
			throw new UnsafeSqlException("No SQL was produced");
		}
		if (sql.length() > MAX_SQL_LENGTH) {
			throw new UnsafeSqlException("SQL is longer than " + MAX_SQL_LENGTH + " characters");
		}
		var statement = parseSingle(sql);
		if (!(statement instanceof Select select)) {
			throw new UnsafeSqlException("Only SELECT queries are allowed");
		}
		if (select.getWithItemsList() != null
				&& select.getWithItemsList().stream().anyMatch(item -> !(item.getStatement() instanceof Select))) {
			throw new UnsafeSqlException("WITH may only contain SELECT queries");
		}
		requireAllowedTables(select, schema);
		var rendered = select.toString();
		scanTokens(rendered, schema);
		return rendered;
	}

	private static Statement parseSingle(String sql) {
		try {
			var statements = CCJSqlParserUtil.parseStatements(sql).getStatements();
			if (statements.size() != 1) {
				throw new UnsafeSqlException("Exactly one statement is allowed, got " + statements.size());
			}
			return statements.getFirst();
		}
		catch (JSQLParserException | RuntimeException e) {
			if (e instanceof UnsafeSqlException unsafe) {
				throw unsafe;
			}
			// JSqlParser itself fails on some inputs (e.g. xmltable): refuse rather than guess.
			throw new UnsafeSqlException("SQL could not be parsed");
		}
	}

	private static void requireAllowedTables(Select select, AiSchema schema) {
		var cteNames = new ArrayList<String>();
		if (select.getWithItemsList() != null) {
			select.getWithItemsList().forEach(item -> cteNames.add(normalize(item.getAlias().getName())));
		}
		for (var table : TableFinder.tablesIn(select)) {
			var schemaName = normalize(table.getSchemaName());
			var name = normalize(table.getName());
			boolean cte = schemaName == null && cteNames.contains(name);
			boolean view = (schemaName == null || schemaName.equals(schema.name())) && schema.viewNames().contains(name);
			if (!cte && !view) {
				throw new UnsafeSqlException(
						"Table " + printable(table.getFullyQualifiedName()) + " is not allowed; use only: " + schema.viewNames());
			}
		}
	}

	private static void scanTokens(String sql, AiSchema schema) {
		var tokens = Tokens.of(sql);
		for (int i = 0; i < tokens.size(); i++) {
			var token = tokens.get(i);
			if (token.kind() == Kind.FORBIDDEN) {
				throw new UnsafeSqlException("Comments, dollar quotes and statement separators are not allowed");
			}
			if (token.kind() != Kind.WORD && token.kind() != Kind.QUOTED_NAME) {
				continue;
			}
			var word = token.text().toLowerCase(Locale.ROOT);
			if (FORBIDDEN_WORDS.contains(word)) {
				throw new UnsafeSqlException("'" + word.toUpperCase(Locale.ROOT) + "' is not allowed in a question query");
			}
			if (OBJECT_LOOKUP_TYPES.contains(word.startsWith("_") ? word.substring(1) : word)) {
				throw new UnsafeSqlException("Casts to " + printable(word) + " are not allowed");
			}
			if (schema.systemNames().contains(word)) {
				throw new UnsafeSqlException("System object " + printable(word) + " is not allowed");
			}
			if (afterDot(tokens, i) && schema.functionNames().contains(word) && !schema.columnNames().contains(word)) {
				throw new UnsafeSqlException(
						printable(word) + " after a dot is a function call in PostgreSQL; rename that alias, or call allowed functions as f(x)");
			}
			boolean call = i + 1 < tokens.size() && tokens.get(i + 1).text().equals("(");
			boolean keyword = token.kind() == Kind.WORD && KEYWORDS_BEFORE_PARENTHESIS.contains(word);
			if (call && !keyword && !ALLOWED_FUNCTIONS.contains(word)) {
				throw new UnsafeSqlException("Function " + printable(word) + " is not allowed");
			}
		}
	}

	/** After "." or a number ending in one: "(1).f", "t.f", "1.f" all put f in field position. */
	private static boolean afterDot(List<Token> tokens, int i) {
		if (i == 0) {
			return false;
		}
		var previous = tokens.get(i - 1);
		return previous.text().endsWith(".") && (previous.kind() == Kind.SYMBOL || previous.kind() == Kind.NUMBER);
	}

	private static String normalize(String identifier) {
		if (identifier == null) {
			return null;
		}
		var unquoted = identifier.length() > 1 && identifier.startsWith("\"") && identifier.endsWith("\"")
				? identifier.substring(1, identifier.length() - 1) : identifier;
		return unquoted.toLowerCase(Locale.ROOT);
	}

	/** Model-controlled text in messages that end up in logs: one line, bounded. */
	static String printable(String text) {
		var oneLine = text.replaceAll("\\p{Cntrl}", " ");
		return oneLine.length() <= 64 ? oneLine : oneLine.substring(0, 64) + "…";
	}

	private enum Kind {
		WORD, QUOTED_NAME, STRING, NUMBER, SYMBOL, FORBIDDEN
	}

	private record Token(Kind kind, String text) {
	}

	/** A small PostgreSQL lexer: enough to tell words, quoted names and string literals apart. */
	private static final class Tokens {

		static List<Token> of(String sql) {
			var tokens = new ArrayList<Token>();
			int i = 0;
			while (i < sql.length()) {
				char c = sql.charAt(i);
				if (Character.isWhitespace(c)) {
					i++;
				}
				else if (c == '\'' || c == '"') {
					int end = closingQuote(sql, i);
					var body = sql.substring(i + 1, end).replace(String.valueOf(c) + c, String.valueOf(c));
					tokens.add(new Token(c == '\'' ? Kind.STRING : Kind.QUOTED_NAME, body));
					i = end + 1;
				}
				else if (Character.isLetter(c) || c == '_') {
					int start = i;
					while (i < sql.length() && (Character.isLetterOrDigit(sql.charAt(i)) || sql.charAt(i) == '_')) {
						i++;
					}
					// A word glued to '$' or a quote (E'..', U&'..', a$b) is not something a question needs.
					if (i < sql.length() && (sql.charAt(i) == '$' || sql.charAt(i) == '\'' || sql.charAt(i) == '&')) {
						tokens.add(new Token(Kind.FORBIDDEN, sql.substring(start, i + 1)));
						i++;
					}
					else {
						tokens.add(new Token(Kind.WORD, sql.substring(start, i)));
					}
				}
				else if (Character.isDigit(c)) {
					int start = i;
					while (i < sql.length() && (Character.isDigit(sql.charAt(i)) || sql.charAt(i) == '.')) {
						i++;
					}
					tokens.add(new Token(Kind.NUMBER, sql.substring(start, i)));
				}
				else if (startsComment(sql, i) || c == '$' || c == ';' || c == '\\' || c == '#') {
					tokens.add(new Token(Kind.FORBIDDEN, String.valueOf(c)));
					i++;
				}
				else {
					tokens.add(new Token(Kind.SYMBOL, String.valueOf(c)));
					i++;
				}
			}
			return tokens;
		}

		private static int closingQuote(String sql, int open) {
			char quote = sql.charAt(open);
			for (int i = open + 1; i < sql.length(); i++) {
				if (sql.charAt(i) == quote) {
					if (i + 1 < sql.length() && sql.charAt(i + 1) == quote) {
						i++;
					}
					else {
						return i;
					}
				}
			}
			throw new UnsafeSqlException("Unterminated quote");
		}

		private static boolean startsComment(String sql, int i) {
			return i + 1 < sql.length()
					&& ((sql.charAt(i) == '-' && sql.charAt(i + 1) == '-') || (sql.charAt(i) == '/' && sql.charAt(i + 1) == '*'));
		}
	}

	/** JSqlParser's table finder, keeping the parsed tables rather than their names. */
	private static final class TableFinder extends TablesNamesFinder<Void> {

		private final List<Table> tables = new ArrayList<>();

		static List<Table> tablesIn(Statement statement) {
			var finder = new TableFinder();
			finder.getTables(statement);
			return finder.tables;
		}

		@Override
		public <S> Void visit(Table table, S context) {
			tables.add(table);
			return super.visit(table, context);
		}
	}
}
