package dev.stockflow.orders;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;

import dev.stockflow.IntegrationTest;
import org.junit.jupiter.api.Test;
import org.springframework.http.ResponseEntity;

class IdempotencyIT extends IntegrationTest {

	@Test
	void retryWithSameKeyReturnsSameOrderAndReservesOnce() {
		var sku = uniqueSku();
		inventory.registerProduct(sku, "Widget", 5);
		var key = uniqueKey();

		var first = place(key, sku, 2);
		var retry = place(key, sku, 2);

		assertThat(first.getStatusCode().value()).isEqualTo(201);
		assertThat(retry.getStatusCode().value()).isEqualTo(200);
		assertThat(retry.getHeaders().getFirst("Idempotent-Replayed")).isEqualTo("true");
		assertThat(retry.getBody().id()).isEqualTo(first.getBody().id());
		assertThat(inventory.level(sku).orElseThrow().reserved()).isEqualTo(2);
	}

	@Test
	void concurrentRetriesWithSameKeyCreateOneOrder() throws Exception {
		var sku = uniqueSku();
		inventory.registerProduct(sku, "Widget", 100);
		var key = uniqueKey();

		var startGun = new CountDownLatch(1);
		List<Future<ResponseEntity<OrderView>>> futures = new ArrayList<>();
		try (var pool = Executors.newFixedThreadPool(10)) {
			for (int i = 0; i < 10; i++) {
				futures.add(pool.submit(() -> {
					startGun.await();
					return place(key, sku, 3);
				}));
			}
			startGun.countDown();
		}

		var ids = new HashSet<UUID>();
		for (var f : futures) {
			ids.add(f.get().getBody().id());
		}
		assertThat(ids).hasSize(1);
		assertThat(inventory.level(sku).orElseThrow().reserved()).isEqualTo(3);
	}

	@Test
	void sameKeyWithDifferentBodyIsRejected() {
		var sku = uniqueSku();
		inventory.registerProduct(sku, "Widget", 5);
		var key = uniqueKey();

		place(key, sku, 1);
		var conflicting = http.post()
			.uri("/api/orders")
			.header("Idempotency-Key", key)
			.body(Map.of("lines", List.of(Map.of("sku", sku, "quantity", 4))))
			.retrieve()
			.toBodilessEntity();

		assertThat(conflicting.getStatusCode().value()).isEqualTo(422);
		assertThat(inventory.level(sku).orElseThrow().reserved()).isEqualTo(1);
	}

	@Test
	void missingKeyIsBadRequest() {
		var response = http.post()
			.uri("/api/orders")
			.body(Map.of("lines", List.of(Map.of("sku", "X", "quantity", 1))))
			.retrieve()
			.toBodilessEntity();
		assertThat(response.getStatusCode().value()).isEqualTo(400);
	}

	private ResponseEntity<OrderView> place(String key, String sku, int qty) {
		return http.post()
			.uri("/api/orders")
			.header("Idempotency-Key", key)
			.body(Map.of("lines", List.of(Map.of("sku", sku, "quantity", qty))))
			.retrieve()
			.toEntity(OrderView.class);
	}
}
