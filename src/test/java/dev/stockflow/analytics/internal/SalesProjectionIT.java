package dev.stockflow.analytics.internal;

import static java.util.concurrent.TimeUnit.SECONDS;
import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;

import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.LocalTime;
import java.time.ZoneOffset;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import dev.stockflow.IntegrationTest;
import dev.stockflow.analytics.DailySales;
import dev.stockflow.analytics.Sales;
import org.apache.kafka.clients.consumer.ConsumerConfig;
import org.apache.kafka.clients.consumer.KafkaConsumer;
import org.apache.kafka.clients.producer.KafkaProducer;
import org.apache.kafka.clients.producer.ProducerConfig;
import org.apache.kafka.clients.producer.ProducerRecord;
import org.apache.kafka.common.serialization.StringDeserializer;
import org.apache.kafka.common.serialization.StringSerializer;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.HttpStatus;
import org.testcontainers.kafka.KafkaContainer;

/** Orders → outbox → Kafka → analytics consumer → daily sales, including redelivery and bad events. */
class SalesProjectionIT extends IntegrationTest {

	@Autowired
	KafkaContainer kafka;

	@Autowired
	Sales sales;

	@Autowired
	AnalyticsProperties properties;

	private KafkaProducer<String, String> producer;

	@BeforeEach
	void createProducer() {
		producer = new KafkaProducer<>(Map.of(ProducerConfig.BOOTSTRAP_SERVERS_CONFIG, kafka.getBootstrapServers()),
				new StringSerializer(), new StringSerializer());
	}

	@AfterEach
	void closeProducer() {
		producer.close();
	}

	@Test
	void orderLifecycleShowsUpInDailySales() {
		var sku = givenProduct(10);
		var shipped = placeReservedOrder(sku, 3);
		transition(shipped.id(), "pay");
		transition(shipped.id(), "ship");
		transition(placeReservedOrder(sku, 2).id(), "cancel");
		assertThat(placeOrder(uniqueKey(), Map.of(sku, 50)).getStatusCode()).isEqualTo(HttpStatus.CONFLICT);
		var today = LocalDate.ofInstant(shipped.createdAt(), properties.zone());

		awaitSales(sku, today, new DailySales(sku, today, 5, 50, 2, 3));
	}

	@Test
	void redeliveredEventIsCountedOnce() {
		var sku = uniqueSku();
		var orderId = UUID.randomUUID();
		var occurredAt = utc(daysAgo(30), "12:00");
		var reserved = event(orderId, "RESERVED", sku, 4, occurredAt);

		send(orderId, reserved);
		send(orderId, reserved);
		// Same key, same partition: once this one is counted, both copies above have been handled.
		send(orderId, event(orderId, "SHIPPED", sku, 4, occurredAt));

		var day = daysAgo(30);
		awaitSales(sku, day, new DailySales(sku, day, 4, 0, 0, 4));
	}

	@Test
	void everyLineOfAnOrderIsBookedOnItsProduct() {
		var pallets = givenProduct(10);
		var boxes = givenProduct(10);
		var order = placeOrder(uniqueKey(), Map.of(pallets, 2, boxes, 5)).getBody();
		var today = LocalDate.ofInstant(order.createdAt(), properties.zone());

		awaitSales(pallets, today, new DailySales(pallets, today, 2, 0, 0, 0));
		awaitSales(boxes, today, new DailySales(boxes, today, 5, 0, 0, 0));
	}

	@Test
	void cancellationIsBookedOnTheDayItHappened() {
		var sku = uniqueSku();
		var orderId = UUID.randomUUID();

		send(orderId, event(orderId, "RESERVED", sku, 3, utc(daysAgo(20), "10:00")));
		send(orderId, event(orderId, "CANCELLED", sku, 3, utc(daysAgo(19), "10:00")));

		var ordered = daysAgo(20);
		var cancelled = daysAgo(19);
		awaitSales(sku, cancelled, new DailySales(sku, cancelled, 0, 0, 3, 0));
		assertThat(sales.daily(sku, ordered, ordered)).containsExactly(new DailySales(sku, ordered, 3, 0, 0, 0));
	}

	@Test
	void malformedEventGoesToDeadLetterTopicAndDoesNotBlockTheNextOne() {
		var sku = uniqueSku();
		var orderId = UUID.randomUUID();
		var occurredAt = utc(daysAgo(29), "12:00");

		send(orderId, "{ this is not json");
		send(orderId, event(orderId, "RESERVED", sku, 2, occurredAt));

		var day = daysAgo(29);
		awaitSales(sku, day, new DailySales(sku, day, 2, 0, 0, 0));
		awaitDeadLetter(orderId);
	}

	/** A forged event dated in the future or long ago is parked, not booked. */
	@Test
	void eventsAtImplausibleTimesGoToTheDeadLetterTopic() {
		var sku = uniqueSku();
		var future = UUID.randomUUID();
		var ancient = UUID.randomUUID();

		send(future, event(future, "RESERVED", sku, 1, Instant.now().plus(Duration.ofDays(2))));
		send(ancient, event(ancient, "RESERVED", sku, 1, utc(daysAgo(800), "12:00")));

		awaitDeadLetter(future);
		awaitDeadLetter(ancient);
		assertThat(sales.daily(sku, daysAgo(900), daysAgo(-5))).isEmpty();
	}

	@Test
	void eventsAreBookedOnTheLocalDayOfTheShop() {
		var sku = uniqueSku();
		var orderId = UUID.randomUUID();
		// 23:30 UTC is already the next day in Warsaw (UTC+1 or +2).
		send(orderId, event(orderId, "RESERVED", sku, 1, utc(daysAgo(28), "23:30")));

		var day = daysAgo(27);
		awaitSales(sku, day, new DailySales(sku, day, 1, 0, 0, 0));
	}

	/** Dates relative to today: events older than a year are refused as implausible. */
	private static LocalDate daysAgo(int days) {
		return LocalDate.now(ZoneOffset.UTC).minusDays(days);
	}

	private static Instant utc(LocalDate day, String time) {
		return LocalDateTime.of(day, LocalTime.parse(time)).toInstant(ZoneOffset.UTC);
	}

		private void awaitSales(String sku, LocalDate day, DailySales expected) {
		await().atMost(30, SECONDS).untilAsserted(() -> assertThat(sales.daily(sku, day, day)).containsExactly(expected));
	}

	private void send(UUID key, String value) {
		producer.send(new ProducerRecord<>(properties.topic(), key.toString(), value));
		producer.flush();
	}

	private static String event(UUID orderId, String status, String sku, int quantity, Instant occurredAt) {
		return """
				{"orderId":"%s","from":"NEW","to":"%s","reason":null,
				 "lines":[{"sku":"%s","quantity":%d}],"occurredAt":"%s"}
				""".formatted(orderId, status, sku, quantity, occurredAt);
	}

	private void awaitDeadLetter(UUID key) {
		try (var consumer = new KafkaConsumer<>(Map.of(ConsumerConfig.BOOTSTRAP_SERVERS_CONFIG,
				kafka.getBootstrapServers(), ConsumerConfig.GROUP_ID_CONFIG, "test-" + UUID.randomUUID(),
				ConsumerConfig.AUTO_OFFSET_RESET_CONFIG, "earliest"), new StringDeserializer(), new StringDeserializer())) {
			consumer.subscribe(List.of(properties.deadLetterTopic()));
			var keys = new HashSet<String>();
			await().atMost(30, SECONDS).pollInSameThread().pollInterval(Duration.ZERO).until(() -> {
				consumer.poll(Duration.ofMillis(200)).forEach(record -> keys.add(record.key()));
				return keys.contains(key.toString());
			});
		}
	}
}
