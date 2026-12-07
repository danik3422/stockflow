package dev.stockflow.ai.internal;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;

import dev.stockflow.ai.AssistantUnavailableException;
import dev.stockflow.ai.DataAnswer;
import dev.stockflow.ai.DataQuestions;
import dev.stockflow.ai.QuestionNotAnswerableException;
import dev.stockflow.ai.internal.QuestionAudit.Outcome;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import org.springframework.util.Assert;

/**
 * Question → SQL from the model → guard → read-only run → answer in words. SQL that is rejected or
 * fails goes back to the model with the reason, up to {@code repair-attempts} times.
 */
@Service
class DataQuestionService implements DataQuestions {

	private static final Logger log = LoggerFactory.getLogger(DataQuestionService.class);

	private final SchemaCatalog catalog;
	private final SqlWriter sqlWriter;
	private final SqlGuard guard;
	private final ReadOnlyQueryRunner runner;
	private final AnswerWriter answerWriter;
	private final QuestionAudit audit;
	private final AiProperties properties;
	private final Clock clock;

	DataQuestionService(SchemaCatalog catalog, SqlWriter sqlWriter, SqlGuard guard, ReadOnlyQueryRunner runner,
			AnswerWriter answerWriter, QuestionAudit audit, AiProperties properties, Clock clock) {
		this.catalog = catalog;
		this.sqlWriter = sqlWriter;
		this.guard = guard;
		this.runner = runner;
		this.answerWriter = answerWriter;
		this.audit = audit;
		this.properties = properties;
		this.clock = clock;
	}

	@Override
	public DataAnswer ask(String question) {
		Assert.hasText(question, "question is required");
		Assert.isTrue(question.length() <= MAX_QUESTION_LENGTH, "question is longer than " + MAX_QUESTION_LENGTH);
		var startedAt = clock.instant();
		var attempt = new Attempt();
		try {
			var schema = catalog.schema();
			attempt.sql = sqlWriter.write(question, schema);
			while (true) {
				try {
					var checked = guard.check(attempt.sql, schema);
					var result = runner.run(checked);
					var summary = answerWriter.summarize(question, result);
					audit.record(startedAt, question, checked, attempt.number, Outcome.ANSWERED, null, result.rows().size(),
							since(startedAt));
					return new DataAnswer(question, checked, result.columns(), result.rows(), result.truncated(), summary);
				}
				catch (UnsafeSqlException | QueryFailedException problem) {
					if (attempt.number > properties.repairAttempts()) {
						var outcome = problem instanceof UnsafeSqlException ? Outcome.REJECTED : Outcome.FAILED;
						audit.record(startedAt, question, attempt.sql, attempt.number, outcome, problem.getMessage(), null,
								since(startedAt));
						log.info("Question not answered ({}): {}", outcome, SqlGuard.printable(problem.getMessage()));
						throw new QuestionNotAnswerableException();
					}
					attempt.sql = sqlWriter.repair(question, schema, attempt.sql, problem.getMessage());
					attempt.number++;
				}
			}
		}
		catch (AssistantUnavailableException e) {
			log.warn("Language model unavailable: {}", e.getCause().toString());
			audit.record(startedAt, question, attempt.sql, attempt.number, Outcome.FAILED, "Model unavailable: " + e.getCause(),
					null, since(startedAt));
			throw e;
		}
		catch (QuestionNotAnswerableException e) {
			throw e;
		}
		catch (RuntimeException e) {
			// Database down, pool exhausted, a bug: still on record, then the usual 500/503 handling.
			audit.record(startedAt, question, attempt.sql, attempt.number, Outcome.FAILED, e.toString(), null,
					since(startedAt));
			throw e;
		}
	}

	/** The SQL being tried and which try it is (1 = first, 2 = first repair, ...). */
	private static final class Attempt {

		String sql;
		int number = 1;
	}

	private Duration since(Instant start) {
		return Duration.between(start, clock.instant());
	}
}
