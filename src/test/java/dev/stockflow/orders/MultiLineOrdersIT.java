package dev.stockflow.orders;

import static java.util.concurrent.TimeUnit.SECONDS;
import static org.assertj.core.api.Assertions.assertThat;

import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;

import dev.stockflow.IntegrationTest;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.springframework.http.HttpStatus;

class MultiLineOrdersIT extends IntegrationTest {

	@Test
	void orderIsAllOrNothingWhenOneLineLacksStock() {
		var plenty = givenProduct(100);
		var scarce = givenProduct(1);

		var response = placeOrder(uniqueKey(), Map.of(plenty, 5, scarce, 2));

		assertThat(response.getStatusCode()).isEqualTo(HttpStatus.CONFLICT);
		assertThat(response.getBody().status()).isEqualTo(OrderStatus.REJECTED);
		assertThat(response.getBody().statusReason()).isEqualTo(StatusReason.INSUFFICIENT_STOCK);
		assertThat(inventory.level(plenty).orElseThrow().available()).isEqualTo(100);
		assertThat(inventory.level(scarce).orElseThrow().available()).isEqualTo(1);
	}

	@Test
	@Timeout(value = 60, unit = SECONDS)
	void concurrentOrdersForTheSameTwoProductsStayAllOrNothing() throws Exception {
		var a = givenProduct(10);
		var b = givenProduct(5);

		var startGun = new CountDownLatch(1);
		List<Future<Integer>> responses = new ArrayList<>();
		try (var pool = Executors.newFixedThreadPool(20)) {
			for (int i = 0; i < 20; i++) {
				var lines = new LinkedHashMap<String, Integer>();
				if (i % 2 == 0) {
					lines.put(a, 1);
					lines.put(b, 1);
				}
				else {
					lines.put(b, 1);
					lines.put(a, 1);
				}
				responses.add(pool.submit(() -> {
					startGun.await();
					return placeOrder(uniqueKey(), lines).getStatusCode().value();
				}));
			}
			startGun.countDown();
		}
		var statuses = new ArrayList<Integer>();
		for (var response : responses) {
			statuses.add(response.get(30, SECONDS));
		}

		assertThat(statuses).containsOnly(201, 409);
		assertThat(Collections.frequency(statuses, 201)).isEqualTo(5);
		assertThat(inventory.level(a).orElseThrow().available()).isEqualTo(5);
		assertThat(inventory.level(b).orElseThrow().available()).isZero();
	}

	@Test
	void sameSkuOnTwoLinesIsMerged() {
		var sku = givenProduct(10);

		var lines = List.of(Map.of("sku", sku, "quantity", 2), Map.of("sku", sku, "quantity", 3));
		var order = http.post()
			.uri("/api/orders")
			.header("Idempotency-Key", uniqueKey())
			.body(Map.of("lines", lines))
			.retrieve()
			.body(OrderView.class);

		assertThat(order.lines()).containsExactly(new OrderLineView(sku, 5));
		assertThat(inventory.level(sku).orElseThrow().reserved()).isEqualTo(5);
	}
}
