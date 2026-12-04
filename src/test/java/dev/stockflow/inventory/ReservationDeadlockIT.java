package dev.stockflow.inventory;

import static java.util.concurrent.TimeUnit.SECONDS;
import static org.assertj.core.api.Assertions.assertThat;

import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;

import dev.stockflow.IntegrationTest;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * Calls the inventory API directly (bypassing the orders module, which already sorts lines) with
 * the same two SKUs in opposite order. Without lock ordering, PostgreSQL would detect deadlocks and
 * abort some of these transactions.
 */
class ReservationDeadlockIT extends IntegrationTest {

	private static final int RESERVATIONS = 20;

	@Autowired
	TransactionTemplate tx;

	@Test
	@Timeout(value = 60, unit = SECONDS)
	void reservationsListingSkusInOppositeOrderDoNotDeadlock() throws Exception {
		var a = givenProduct(1000);
		var b = givenProduct(1000);
		var aThenB = List.of(new ReservationLine(a, 1), new ReservationLine(b, 1));
		var bThenA = List.of(new ReservationLine(b, 1), new ReservationLine(a, 1));

		var startGun = new CountDownLatch(1);
		List<Future<Boolean>> results = new ArrayList<>();
		try (var pool = Executors.newFixedThreadPool(RESERVATIONS)) {
			for (int i = 0; i < RESERVATIONS; i++) {
				var lines = i % 2 == 0 ? aThenB : bThenA;
				results.add(pool.submit(() -> {
					startGun.await();
					return tx.execute(status -> inventory.tryReserve(UUID.randomUUID(), lines));
				}));
			}
			startGun.countDown();
		}
		for (var result : results) {
			assertThat(result.get(30, SECONDS)).isTrue();
		}

		assertThat(inventory.level(a).orElseThrow().reserved()).isEqualTo(RESERVATIONS);
		assertThat(inventory.level(b).orElseThrow().reserved()).isEqualTo(RESERVATIONS);
	}
}
