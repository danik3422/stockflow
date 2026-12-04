package dev.stockflow.orders;

import static java.util.concurrent.TimeUnit.SECONDS;
import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;

import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import dev.stockflow.IntegrationTest;
import org.apache.kafka.clients.consumer.ConsumerConfig;
import org.apache.kafka.clients.consumer.KafkaConsumer;
import org.apache.kafka.common.serialization.StringDeserializer;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.testcontainers.kafka.KafkaContainer;
import tools.jackson.databind.json.JsonMapper;

/** Status changes travel HTTP → outbox table → Kafka, keyed by order id, in order. */
class OutboxToKafkaIT extends IntegrationTest {

	private static final String TOPIC = "stockflow.orders";

	@Autowired
	KafkaContainer kafka;

	@Autowired
	JdbcClient jdbc;

	@Autowired
	JsonMapper json;

	private KafkaConsumer<String, String> consumer;

	private final List<OrderStatusChanged> received = new ArrayList<>();

	@BeforeEach
	void subscribe() {
		consumer = new KafkaConsumer<>(Map.of(ConsumerConfig.BOOTSTRAP_SERVERS_CONFIG, kafka.getBootstrapServers(),
				ConsumerConfig.GROUP_ID_CONFIG, "test-" + UUID.randomUUID(),
				ConsumerConfig.AUTO_OFFSET_RESET_CONFIG, "earliest"), new StringDeserializer(), new StringDeserializer());
		consumer.subscribe(List.of(TOPIC));
	}

	@AfterEach
	void close() {
		consumer.close();
	}

	@Test
	void everyStatusChangeIsPublishedWithOrderIdAsKeyInOrder() {
		var order = placeReservedOrder(givenProduct(3), 1);
		awaitEvents(order.id(), 1);
		transition(order.id(), "pay");
		awaitEvents(order.id(), 2);
		transition(order.id(), "ship");

		var events = awaitEvents(order.id(), 3);

		assertThat(events).extracting(OrderStatusChanged::to)
			.containsExactly(OrderStatus.RESERVED, OrderStatus.PAID, OrderStatus.SHIPPED);
		assertThat(events.getFirst().lines()).hasSize(1);
	}

	@Test
	void deliveredEventsLeaveNoOutstandingOutboxEntries() {
		var order = placeReservedOrder(givenProduct(3), 1);

		awaitEvents(order.id(), 1);

		await().atMost(10, SECONDS)
			.untilAsserted(() -> assertThat(jdbc
				.sql("SELECT count(*) FROM event_publication WHERE completion_date IS NULL AND serialized_event LIKE :id")
				.param("id", "%" + order.id() + "%")
				.query(Integer.class)
				.single()).isZero());
	}

	/** Polls the topic until {@code count} events keyed by this order arrived. */
	private List<OrderStatusChanged> awaitEvents(UUID orderId, int count) {
		await().atMost(30, SECONDS).pollInSameThread().pollInterval(Duration.ZERO).until(() -> {
			for (var record : consumer.poll(Duration.ofMillis(200))) {
				// Filter by key before parsing: other tests put foreign (even malformed) records on the topic.
				if (orderId.toString().equals(record.key())) {
					var event = json.readValue(record.value(), OrderStatusChanged.class);
					assertThat(event.orderId()).isEqualTo(orderId);
					received.add(event);
				}
			}
			return received.size() >= count;
		});
		return List.copyOf(received);
	}
}
