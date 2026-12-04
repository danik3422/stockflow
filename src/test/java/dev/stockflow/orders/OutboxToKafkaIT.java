package dev.stockflow.orders;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import dev.stockflow.IntegrationTest;
import org.apache.kafka.clients.consumer.ConsumerConfig;
import org.apache.kafka.clients.consumer.KafkaConsumer;
import org.apache.kafka.common.serialization.StringDeserializer;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.testcontainers.kafka.KafkaContainer;

/** An order's status change is stored in the outbox and ends up on the Kafka topic. */
class OutboxToKafkaIT extends IntegrationTest {

	@Autowired
	KafkaContainer kafka;

	@Autowired
	JdbcClient jdbc;

	@Test
	void reservedOrderIsPublishedToKafka() {
		var sku = uniqueSku();
		inventory.registerProduct(sku, "Crate", 3);

		var order = http.post()
			.uri("/api/orders")
			.header("Idempotency-Key", uniqueKey())
			.body(Map.of("lines", List.of(Map.of("sku", sku, "quantity", 1))))
			.retrieve()
			.body(OrderView.class);

		var messages = readTopicUntil(order.id());
		assertThat(messages).anySatisfy(json -> {
			assertThat(json).contains(order.id().toString());
			assertThat(json).contains("\"to\":\"RESERVED\"");
		});

		var outboxRows = jdbc.sql("SELECT count(*) FROM event_publication WHERE serialized_event LIKE :id")
			.param("id", "%" + order.id() + "%")
			.query(Integer.class)
			.single();
		assertThat(outboxRows).isPositive();
	}

	private List<String> readTopicUntil(UUID orderId) {
		var props = Map.<String, Object>of(ConsumerConfig.BOOTSTRAP_SERVERS_CONFIG, kafka.getBootstrapServers(),
				ConsumerConfig.GROUP_ID_CONFIG, "test-" + UUID.randomUUID(),
				ConsumerConfig.AUTO_OFFSET_RESET_CONFIG, "earliest");
		var seen = new ArrayList<String>();
		try (var consumer = new KafkaConsumer<>(props, new StringDeserializer(), new StringDeserializer())) {
			consumer.subscribe(List.of("stockflow.orders"));
			var deadline = System.nanoTime() + Duration.ofSeconds(30).toNanos();
			while (System.nanoTime() < deadline) {
				for (var record : consumer.poll(Duration.ofMillis(500))) {
					seen.add(record.value());
					if (orderId.toString().equals(record.key()) || record.value().contains(orderId.toString())) {
						return seen;
					}
				}
			}
		}
		return seen;
	}
}
