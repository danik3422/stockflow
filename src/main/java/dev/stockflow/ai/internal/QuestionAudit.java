package dev.stockflow.ai.internal;

import java.sql.Timestamp;
import java.time.Duration;
import java.time.Instant;

import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * Append-only log of every question. Each entry commits in its own transaction, so it is kept even
 * when answering failed or a caller's transaction rolls back.
 */
@Repository
class QuestionAudit {

	enum Outcome {
		ANSWERED, REJECTED, FAILED
	}

	private static final int MAX_DETAIL_LENGTH = 1_000;
	private static final int MAX_SQL_LENGTH = 10_000;

	private final JdbcClient jdbc;
	private final TransactionTemplate ownTransaction;

	QuestionAudit(JdbcClient jdbc, PlatformTransactionManager transactions) {
		this.jdbc = jdbc;
		this.ownTransaction = new TransactionTemplate(transactions);
		this.ownTransaction.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);
	}

	/** @param attempts SQL attempts made: 1 plus the number of repairs */
	void record(Instant askedAt, String question, String sql, int attempts, Outcome outcome, String detail,
			Integer rowCount, Duration duration) {
		ownTransaction.executeWithoutResult(status -> insert(askedAt, question, sql, attempts, outcome, detail, rowCount,
				duration));
	}

	private void insert(Instant askedAt, String question, String sql, int attempts, Outcome outcome, String detail,
			Integer rowCount, Duration duration) {
		jdbc.sql("""
				INSERT INTO ai_question (asked_at, question, generated_sql, attempts, outcome, detail, row_count, duration_ms)
				VALUES (:askedAt, :question, :sql, :attempts, :outcome, :detail, :rowCount, :durationMs)
				""")
			.param("askedAt", Timestamp.from(askedAt))
			.param("question", question)
			.param("sql", truncate(sql, MAX_SQL_LENGTH))
			.param("attempts", attempts)
			.param("outcome", outcome.name())
			.param("detail", truncate(detail, MAX_DETAIL_LENGTH))
			.param("rowCount", rowCount)
			.param("durationMs", duration.toMillis())
			.update();
	}

	private static String truncate(String text, int max) {
		return text == null || text.length() <= max ? text : text.substring(0, max);
	}
}
