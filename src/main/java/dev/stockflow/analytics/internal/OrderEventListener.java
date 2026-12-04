package dev.stockflow.analytics.internal;

import org.apache.kafka.clients.consumer.ConsumerRecord;
import org.springframework.kafka.annotation.KafkaListener;
import org.springframework.stereotype.Component;
import tools.jackson.databind.json.JsonMapper;

/**
 * Consumes the order topic. The offset is committed only after {@link SalesProjection#apply}
 * committed, so a crash in between means redelivery, which the projection deduplicates.
 * Failures are retried and then parked on the dead-letter topic (see {@link AnalyticsKafkaConfiguration}).
 * <p>
 * Takes the raw record and parses it here, so the JSON contract is decided by {@link OrderEvent}
 * alone and not by whichever message converter the application registers for Kafka. Values are
 * bytes because Spring Modulith's Kafka externalization configures byte-array (de)serializers.
 */
@Component
class OrderEventListener {

	private final SalesProjection projection;
	private final JsonMapper json;

	OrderEventListener(SalesProjection projection, JsonMapper json) {
		this.projection = projection;
		this.json = json;
	}

	@KafkaListener(id = "analytics", groupId = "stockflow-analytics", topics = "${stockflow.analytics.topic}",
			containerFactory = AnalyticsKafkaConfiguration.LISTENER_FACTORY)
	void on(ConsumerRecord<String, byte[]> record) {
		projection.apply(json.readValue(record.value(), OrderEvent.class));
	}
}
