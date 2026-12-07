package dev.stockflow.analytics.internal;

import org.apache.kafka.clients.admin.NewTopic;
import org.apache.kafka.common.TopicPartition;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.kafka.autoconfigure.ConcurrentKafkaListenerContainerFactoryConfigurer;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.dao.DataAccessResourceFailureException;
import org.springframework.dao.TransientDataAccessException;
import org.springframework.kafka.config.ConcurrentKafkaListenerContainerFactory;
import org.springframework.kafka.config.TopicBuilder;
import org.springframework.kafka.core.ConsumerFactory;
import org.springframework.kafka.core.KafkaOperations;
import org.springframework.kafka.listener.DeadLetterPublishingRecoverer;
import org.springframework.kafka.listener.DefaultErrorHandler;
import org.springframework.transaction.CannotCreateTransactionException;
import org.springframework.util.backoff.BackOff;
import org.springframework.util.backoff.ExponentialBackOff;
import org.springframework.util.backoff.FixedBackOff;
import tools.jackson.core.JacksonException;

/**
 * Error handling for the order-event listener, on its own container factory so other modules'
 * listeners are not affected:
 * <ul>
 * <li>Database unavailable: retry with growing pauses (up to a minute) for as long as it takes. The
 * partition waits, which is right: every other event would fail the same way, and moving them all to
 * the dead-letter topic would silently drop sales.</li>
 * <li>Any other failure: a few quick retries, then the dead-letter topic, so one bad event cannot
 * stop the rest.</li>
 * <li>Malformed events (bad JSON, missing fields): straight to the dead-letter topic.</li>
 * </ul>
 * Events in the dead-letter topic can be replayed onto the main topic once fixed: the projection
 * deduplicates, so replaying is always safe.
 */
@Configuration(proxyBeanMethods = false)
class AnalyticsKafkaConfiguration {

	static final String LISTENER_FACTORY = "analyticsListenerFactory";

	private static final Logger log = LoggerFactory.getLogger(AnalyticsKafkaConfiguration.class);

	private static final long MAX_DATABASE_RETRY_INTERVAL_MS = 60_000;

	@Bean(LISTENER_FACTORY)
	ConcurrentKafkaListenerContainerFactory<Object, Object> analyticsListenerFactory(
			ConcurrentKafkaListenerContainerFactoryConfigurer configurer, ConsumerFactory<Object, Object> consumerFactory,
			KafkaOperations<?, ?> kafka, AnalyticsProperties properties) {
		var factory = new ConcurrentKafkaListenerContainerFactory<Object, Object>();
		configurer.configure(factory, consumerFactory);
		factory.setCommonErrorHandler(errorHandler(kafka, properties));
		return factory;
	}

	/** Created up front: a broker that does not auto-create topics would otherwise block the partition. */
	@Bean
	NewTopic analyticsDeadLetterTopic(AnalyticsProperties properties) {
		return TopicBuilder.name(properties.deadLetterTopic()).build();
	}

	private static DefaultErrorHandler errorHandler(KafkaOperations<?, ?> kafka, AnalyticsProperties properties) {
		// Partition -1: let Kafka pick, so the dead-letter topic may have fewer partitions than the source.
		var deadLetters = new DeadLetterPublishingRecoverer(kafka, (record, exception) -> {
			// The key comes from whoever wrote to the topic: no control characters in the log.
			var key = String.valueOf(record.key()).replaceAll("\\p{Cntrl}", "?");
			log.error("Order event {} (offset {}) could not be processed, moving it to {}", key,
					record.offset(), properties.deadLetterTopic(), exception);
			return new TopicPartition(properties.deadLetterTopic(), -1);
		});
		var handler = new DefaultErrorHandler(deadLetters,
				new FixedBackOff(properties.retryInterval().toMillis(), properties.retries()));
		handler.setBackOffFunction((record, exception) -> backOffFor(exception, properties));
		// IllegalArgumentException: a null (tombstone) value. Assert failures inside OrderEvent's
		// constructor arrive wrapped by Jackson, as a JacksonException.
		handler.addNotRetryableExceptions(JacksonException.class, IllegalArgumentException.class);
		return handler;
	}

	/** @return a back-off that never gives up if the database is unreachable, else {@code null} (the default) */
	static BackOff backOffFor(Exception exception, AnalyticsProperties properties) {
		if (!isDatabaseUnavailable(exception)) {
			return null;
		}
		var backOff = new ExponentialBackOff(properties.retryInterval().toMillis(), 2.0);
		backOff.setMaxInterval(MAX_DATABASE_RETRY_INTERVAL_MS);
		return backOff;
	}

	private static boolean isDatabaseUnavailable(Throwable exception) {
		for (var cause = exception; cause != null; cause = cause.getCause()) {
			// Covers connection failures (CannotGetJdbcConnectionException is a resource failure) and lock timeouts.
			if (cause instanceof TransientDataAccessException || cause instanceof DataAccessResourceFailureException
					|| cause instanceof CannotCreateTransactionException) {
				return true;
			}
		}
		return false;
	}
}
