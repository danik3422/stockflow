package dev.stockflow.orders;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;

import dev.stockflow.IntegrationTest;
import org.junit.jupiter.api.RepeatedTest;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.simple.JdbcClient;

/**
 * The headline test: 50 customers hit "buy" at the same moment for the last 10 units. Exactly 10
 * must win, 40 must be rejected, and stock must never go negative.
 */
class ConcurrentOrdersIT extends IntegrationTest {

	private static final int STOCK = 10;
	private static final int CUSTOMERS = 50;

	@Autowired
	JdbcClient jdbc;

	@RepeatedTest(3)
	void fiftyParallelOrdersForTenUnitsNeverOversell() throws Exception {
		var sku = uniqueSku();
		inventory.registerProduct(sku, "Last pallet", STOCK);

		var startGun = new CountDownLatch(1);
		List<Future<Integer>> results = new ArrayList<>();
		try (var pool = Executors.newFixedThreadPool(CUSTOMERS)) {
			for (int i = 0; i < CUSTOMERS; i++) {
				results.add(pool.submit(() -> {
					startGun.await();
					return http.post()
						.uri("/api/orders")
						.header("Idempotency-Key", uniqueKey())
						.body(Map.of("lines", List.of(Map.of("sku", sku, "quantity", 1))))
						.retrieve()
						.toBodilessEntity()
						.getStatusCode()
						.value();
				}));
			}
			startGun.countDown();
		}

		var statuses = new ArrayList<Integer>();
		for (var result : results) {
			statuses.add(result.get());
		}

		assertThat(statuses).filteredOn(s -> s == 201).hasSize(STOCK);
		assertThat(statuses).filteredOn(s -> s == 409).hasSize(CUSTOMERS - STOCK);

		var level = inventory.level(sku).orElseThrow();
		assertThat(level.available()).isZero();
		assertThat(level.reserved()).isEqualTo(STOCK);

		var reservedOrders = jdbc.sql("""
				SELECT count(*) FROM orders o JOIN order_line l ON l.order_id = o.id
				WHERE l.sku = :sku AND o.status = 'RESERVED'
				""").param("sku", sku).query(Integer.class).single();
		assertThat(reservedOrders).isEqualTo(STOCK);
	}
}
