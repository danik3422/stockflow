package dev.stockflow.ai.internal;

import java.sql.Connection;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.LocalDateTime;
import java.time.OffsetDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;

import com.zaxxer.hikari.HikariConfig;
import com.zaxxer.hikari.HikariDataSource;
import org.springframework.beans.factory.DisposableBean;
import org.springframework.boot.jdbc.autoconfigure.JdbcConnectionDetails;
import org.springframework.stereotype.Component;

/**
 * Runs generated SQL so that the database itself enforces the limits, whatever the query does.
 * <ul>
 * <li><b>Own login, own pool.</b> Connections log in as the reader role, which can read the AI views
 * and nothing else. Unlike {@code SET ROLE} on the application's connection, there is no other
 * role the query could switch back to (e.g. with {@code set_config('role', 'none', true)}).</li>
 * <li><b>Always rolled back.</b> The transaction is read-only and never committed, so even settings
 * a query changes with {@code set_config(..., false)} are undone and cannot poison the pool.</li>
 * <li><b>Bounded.</b> Statement timeout, at most {@code max-rows} rows and {@code MAX_RESULT_CHARS}
 * characters of data.</li>
 * </ul>
 * Separate from the application's pool, so slow questions can never starve orders.
 */
@Component
class ReadOnlyQueryRunner implements DisposableBean {

	/** Results larger than this are refused: the client, the summary prompt and memory stay small. */
	static final int MAX_RESULT_CHARS = 1_000_000;

	/** Errors caused by the query itself, which the model may fix: 42 syntax or access rule violation. */
	private static final String QUERY_ERROR_CLASS = "42";

	private static final String MAX_RESULT_BUFFER = "8M";

	private static final String TOO_LARGE = "The result is too large; aggregate it or select fewer columns";

	/** Errors about the data (22) may quote values; only their code is passed on. */
	private static final String DATA_ERROR_CLASS = "22";

	private static final Set<String> QUERY_ERROR_STATES = Set.of(
			"57014", // statement timeout
			"25006", // write attempted in a read-only transaction
			"54001"); // statement too complex

	private final HikariDataSource readerPool;
	private final AiProperties properties;

	ReadOnlyQueryRunner(JdbcConnectionDetails database, AiProperties properties) {
		this.properties = properties;
		var config = new HikariConfig();
		config.setPoolName("ai-reader");
		config.setJdbcUrl(database.getJdbcUrl());
		config.setUsername(properties.reader().username());
		config.setPassword(properties.reader().password());
		config.setMaximumPoolSize(properties.reader().poolSize());
		config.setAutoCommit(false);
		config.setReadOnly(true);
		// The driver fails before it buffers more than this; the row and character caps below act too
		// late for one huge value (json_agg over a cross join), which arrives whole.
		config.addDataSourceProperty("maxResultBuffer", MAX_RESULT_BUFFER);
		// Do not connect at startup: the application must start even before migration V9 ran on a new database.
		config.setInitializationFailTimeout(-1);
		this.readerPool = new HikariDataSource(config);
	}

	/**
	 * @throws QueryFailedException if the database refuses or aborts the query because of the query
	 * itself; other failures (database down, pool exhausted) are rethrown as {@link IllegalStateException}
	 */
	QueryResult run(String sql) {
		try (var connection = readerPool.getConnection()) {
			QueryResult result;
			try {
				result = runInTransaction(connection, sql);
			}
			catch (SQLException | RuntimeException queryFailure) {
				resetOrEvict(connection, queryFailure);
				throw queryFailure;
			}
			resetOrEvict(connection, null);
			return result;
		}
		catch (SQLException e) {
			if (exceededResultBuffer(e)) {
				throw new QueryFailedException(TOO_LARGE, e);
			}
			if (causedByQuery(e)) {
				throw new QueryFailedException(describe(e), e);
			}
			throw new IllegalStateException("AI reader database access failed (SQLState " + e.getSQLState() + ")", e);
		}
	}

	/**
	 * Rolling back undoes everything a query can change in its session except session-level advisory
	 * locks, which would otherwise stay held on the pooled connection (e.g. Flyway's migration lock).
	 * A connection that cannot be reset is removed from the pool.
	 */
	private void resetOrEvict(Connection connection, Exception queryFailure) {
		try {
			reset(connection);
		}
		catch (SQLException e) {
			// The driver may have closed it (e.g. after maxResultBuffer); never hand it out again.
			readerPool.evictConnection(connection);
			if (queryFailure != null) {
				queryFailure.addSuppressed(e);
			}
		}
	}

	private static void reset(Connection connection) throws SQLException {
		connection.rollback();
		try (var statement = connection.createStatement()) {
			statement.execute("SELECT pg_advisory_unlock_all()");
		}
		connection.rollback();
	}

	private QueryResult runInTransaction(Connection connection, String sql) throws SQLException {
		try (var statement = connection.createStatement()) {
			// The database must get exactly the text the guard checked: no {fn ...} escape rewriting.
			statement.setEscapeProcessing(false);
			// Deliberately explicit: read-only must not depend on how the driver maps setReadOnly().
			statement.execute("SET TRANSACTION READ ONLY");
			// Values come from validated configuration (AiProperties), never from the model.
			statement.execute("SET LOCAL search_path = " + properties.schema());
			statement.execute("SET LOCAL statement_timeout = " + properties.statementTimeout().toMillis());
			statement.execute("SET LOCAL TIME ZONE '" + properties.zone().getId() + "'");
			// One more than allowed, to tell whether the result was cut off.
			statement.setMaxRows(properties.maxRows() + 1);
			statement.setFetchSize(properties.maxRows() + 1);
			try (var resultSet = statement.executeQuery(sql)) {
				return read(resultSet);
			}
		}
	}

	private QueryResult read(ResultSet resultSet) throws SQLException {
		var columns = columns(resultSet);
		var rows = new ArrayList<List<Object>>();
		long chars = 0;
		while (resultSet.next()) {
			if (rows.size() == properties.maxRows()) {
				return new QueryResult(columns, rows, true);
			}
			var row = new ArrayList<Object>(columns.size());
			for (int i = 1; i <= columns.size(); i++) {
				var value = valueAt(resultSet, i);
				chars += value == null ? 4 : value.toString().length();
				row.add(value);
			}
			if (chars > MAX_RESULT_CHARS) {
				throw new QueryFailedException(TOO_LARGE, null);
			}
			rows.add(row);
		}
		return new QueryResult(columns, rows, false);
	}

	private static List<String> columns(ResultSet resultSet) throws SQLException {
		var metaData = resultSet.getMetaData();
		var columns = new ArrayList<String>(metaData.getColumnCount());
		for (int i = 1; i <= metaData.getColumnCount(); i++) {
			columns.add(metaData.getColumnLabel(i));
		}
		return columns;
	}

	/** JSON-friendly values; timestamps in the shop's time zone, like the session. */
	private Object valueAt(ResultSet resultSet, int column) throws SQLException {
		return switch (resultSet.getMetaData().getColumnTypeName(column)) {
			case "timestamptz" -> {
				var value = resultSet.getObject(column, OffsetDateTime.class);
				yield value == null ? null : value.atZoneSameInstant(properties.zone()).toOffsetDateTime();
			}
			case "timestamp" -> resultSet.getObject(column, LocalDateTime.class);
			default -> switch (resultSet.getObject(column)) {
				case null -> null;
				case java.sql.Date date -> date.toLocalDate();
				case Number number -> number;
				case Boolean bool -> bool;
				case Object other -> other.toString();
			};
		};
	}

	/**
	 * pgjdbc reports maxResultBuffer as a communication error (08S01) and closes the connection; the
	 * message, somewhere in the cause chain, is all that tells it apart from a real network failure.
	 */
	private static boolean exceededResultBuffer(SQLException e) {
		for (Throwable cause = e; cause != null; cause = cause.getCause()) {
			if (cause.getMessage() != null && cause.getMessage().contains("maxResultBuffer")) {
				return true;
			}
		}
		return false;
	}

	private static boolean causedByQuery(SQLException e) {
		var state = e.getSQLState();
		return state != null && (QUERY_ERROR_STATES.contains(state) || state.startsWith(QUERY_ERROR_CLASS)
				|| state.startsWith(DATA_ERROR_CLASS));
	}

	/**
	 * What the model and the audit log get to see. PostgreSQL's message for query errors names
	 * columns and functions, which helps the model; data errors may quote stored values, so only
	 * their code is passed on.
	 */
	private static String describe(SQLException e) {
		if (e.getSQLState().startsWith(DATA_ERROR_CLASS)) {
			return "Data error (SQLState " + e.getSQLState() + "), check casts and comparisons";
		}
		var message = e.getMessage() == null ? "SQLState " + e.getSQLState() : e.getMessage();
		return message.lines().findFirst().orElse(message);
	}

	@Override
	public void destroy() {
		readerPool.close();
	}
}
