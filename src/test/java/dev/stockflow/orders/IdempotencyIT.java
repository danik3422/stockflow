package dev.stockflow.orders;

import static java.util.concurrent.TimeUnit.SECONDS;
import static org.assertj.core.api.Assertions.assertThat;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;

import dev.stockflow.IntegrationTest;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;

class IdempotencyIT extends IntegrationTest {

	private static final String REPLAYED = "Idempotent-Replayed";

	@Test
	void retryWithSameKeyReturnsSameOrderAndReservesOnce() {
		var sku = givenProduct(5);
		var key = uniqueKey();

		var first = placeOrder(key, Map.of(sku, 2));
		var retry = placeOrder(key, Map.of(sku, 2));

		assertThat(first.getStatusCode()).isEqualTo(HttpStatus.CREATED);
		assertThat(first.getHeaders().getFirst(REPLAYED)).isEqualTo("false");
		assertThat(retry.getStatusCode()).isEqualTo(HttpStatus.OK);
		assertThat(retry.getHeaders().getFirst(REPLAYED)).isEqualTo("true");
		assertThat(retry.getBody().id()).isEqualTo(first.getBody().id());
		assertThat(inventory.level(sku).orElseThrow().reserved()).isEqualTo(2);
	}

	@Test
	@Timeout(value = 60, unit = SECONDS)
	void concurrentRetriesWithSameKeyCreateOneOrder() throws Exception {
		var sku = givenProduct(100);
		var key = uniqueKey();

		var startGun = new CountDownLatch(1);
		List<Future<ResponseEntity<OrderView>>> futures = new ArrayList<>();
		try (var pool = Executors.newFixedThreadPool(10)) {
			for (int i = 0; i < 10; i++) {
				futures.add(pool.submit(() -> {
					startGun.await();
					return placeOrder(key, Map.of(sku, 3));
				}));
			}
			startGun.countDown();
		}
		var responses = new ArrayList<ResponseEntity<OrderView>>();
		for (var future : futures) {
			responses.add(future.get(30, SECONDS));
		}

		assertThat(responses).extracting(ResponseEntity::getStatusCode)
			.containsOnly(HttpStatus.CREATED, HttpStatus.OK)
			.containsOnlyOnce(HttpStatus.CREATED);
		assertThat(responses).extracting(r -> r.getBody().id()).containsOnly(responses.getFirst().getBody().id());
		assertThat(inventory.level(sku).orElseThrow().reserved()).isEqualTo(3);
	}

	@Test
	void sameKeyWithDifferentLinesIsUnprocessable() {
		var sku = givenProduct(5);
		var key = uniqueKey();
		placeOrder(key, Map.of(sku, 1));

		var conflicting = http.post()
			.uri("/api/orders")
			.header("Idempotency-Key", key)
			.body(Map.of("lines", List.of(Map.of("sku", sku, "quantity", 4))))
			.retrieve()
			.toBodilessEntity();

		assertThat(conflicting.getStatusCode()).isEqualTo(HttpStatus.UNPROCESSABLE_CONTENT);
		assertThat(inventory.level(sku).orElseThrow().reserved()).isEqualTo(1);
	}

	@Test
	void retryWithLinesInDifferentOrderIsTheSameRequest() {
		var a = givenProduct(5);
		var b = givenProduct(5);
		var key = uniqueKey();

		var first = http.post()
			.uri("/api/orders")
			.header("Idempotency-Key", key)
			.body(Map.of("lines", List.of(Map.of("sku", a, "quantity", 1), Map.of("sku", b, "quantity", 2))))
			.retrieve()
			.body(OrderView.class);
		var retry = http.post()
			.uri("/api/orders")
			.header("Idempotency-Key", key)
			.body(Map.of("lines", List.of(Map.of("sku", b, "quantity", 2), Map.of("sku", a, "quantity", 1))))
			.retrieve()
			.toEntity(OrderView.class);

		assertThat(retry.getStatusCode()).isEqualTo(HttpStatus.OK);
		assertThat(retry.getBody().id()).isEqualTo(first.id());
	}
}
