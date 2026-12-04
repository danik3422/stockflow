package dev.stockflow.analytics.internal;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Duration;
import java.time.ZoneId;

import org.junit.jupiter.api.Test;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.dao.PessimisticLockingFailureException;
import org.springframework.jdbc.CannotGetJdbcConnectionException;
import org.springframework.kafka.listener.ListenerExecutionFailedException;
import org.springframework.transaction.CannotCreateTransactionException;
import org.springframework.util.backoff.BackOffExecution;
import org.springframework.util.backoff.ExponentialBackOff;

/** Which failures wait for the database and which go to the dead-letter topic after a few retries. */
class AnalyticsKafkaConfigurationTest {

	private final AnalyticsProperties properties = new AnalyticsProperties("stockflow.orders", "dlt",
			ZoneId.of("Europe/Warsaw"), 3, Duration.ofSeconds(1), 0);

	@Test
	void unreachableDatabaseIsRetriedWithoutLimit() {
		var failures = new Exception[] { new CannotGetJdbcConnectionException("down"),
				new CannotCreateTransactionException("down"), new PessimisticLockingFailureException("lock timeout") };

		for (var failure : failures) {
			var backOff = AnalyticsKafkaConfiguration.backOffFor(new ListenerExecutionFailedException("failed", failure),
					properties);

			assertThat(backOff).isInstanceOf(ExponentialBackOff.class);
			var execution = backOff.start();
			for (int attempt = 0; attempt < 1_000; attempt++) {
				assertThat(execution.nextBackOff()).isNotEqualTo(BackOffExecution.STOP).isLessThanOrEqualTo(60_000);
			}
		}
	}

	@Test
	void otherFailuresUseTheDefaultRetriesThenTheDeadLetterTopic() {
		var failure = new ListenerExecutionFailedException("failed", new DataIntegrityViolationException("bad data"));

		assertThat(AnalyticsKafkaConfiguration.backOffFor(failure, properties)).isNull();
	}
}
