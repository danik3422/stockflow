package dev.stockflow.orders;

import static java.util.concurrent.TimeUnit.SECONDS;
import static org.assertj.core.api.Assertions.assertThat;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;

import dev.stockflow.IntegrationTest;
import dev.stockflow.inventory.MovementType;
import org.junit.jupiter.api.RepeatedTest;
import org.junit.jupiter.api.Timeout;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.simple.JdbcClient;

/**
 * The headline test: 50 customers press "buy" at the same moment for the last 10 units. Exactly 10
 * must win, 40 must be rejected, and stock must never go negative.
 * <p>
 * The 50 HTTP requests are truly concurrent; at the database they are limited by the connection
 * pool (10 by default), exactly as in production. If the {@code available >= :q} guard is removed,
 * the CHECK constraint turns the oversell into 500 responses and {@code containsOnly} fails.
 */
class ConcurrentOrdersIT extends IntegrationTest {

	private static final int STOCK = 10;
	private static final int CUSTOMERS = 50;

	@Autowired
	JdbcClient jdbc;

	@RepeatedTest(3)
	@Timeout(value = 60, unit = SECONDS)
	void fiftyParallelOrdersForTenUnitsNeverOversell() throws Exception {
		var sku = givenProduct(STOCK);

		var startGun = new CountDownLatch(1);
		List<Future<Integer>> responses = new ArrayList<>();
		try (var pool = Executors.newFixedThreadPool(CUSTOMERS)) {
			for (int i = 0; i < CUSTOMERS; i++) {
				responses.add(pool.submit(() -> {
					startGun.await();
					return placeOrder(uniqueKey(), Map.of(sku, 1)).getStatusCode().value();
				}));
			}
			startGun.countDown();
		}
		var statuses = new ArrayList<Integer>();
		for (var response : responses) {
			statuses.add(response.get(30, SECONDS));
		}

		assertThat(statuses).containsOnly(201, 409);
		assertThat(Collections.frequency(statuses, 201)).isEqualTo(STOCK);

		var level = inventory.level(sku).orElseThrow();
		assertThat(level.available()).isZero();
		assertThat(level.reserved()).isEqualTo(STOCK);
		assertThat(inventory.movements(sku, 0, 500)).filteredOn(m -> m.type() == MovementType.RESERVED).hasSize(STOCK);
		assertThat(reservedOrdersFor(sku)).isEqualTo(STOCK);
	}

	private int reservedOrdersFor(String sku) {
		return jdbc.sql("""
				SELECT count(*) FROM orders o JOIN order_line l ON l.order_id = o.id
				 WHERE l.sku = :sku AND o.status = 'RESERVED'
				""").param("sku", sku).query(Integer.class).single();
	}
}
