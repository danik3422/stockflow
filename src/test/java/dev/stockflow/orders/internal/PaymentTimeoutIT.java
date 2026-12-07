package dev.stockflow.orders.internal;

import static java.util.concurrent.TimeUnit.SECONDS;
import static org.assertj.core.api.Assertions.assertThat;

import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.Callable;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.stream.IntStream;

import dev.stockflow.IntegrationTest;
import dev.stockflow.inventory.MovementType;
import dev.stockflow.orders.OrderStatus;
import dev.stockflow.orders.Orders;
import dev.stockflow.orders.StatusReason;
import org.junit.jupiter.api.RepeatedTest;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.simple.JdbcClient;

/** Lives in {@code internal} to call the expiry job's service method directly. */
class PaymentTimeoutIT extends IntegrationTest {

	private static final Duration PAST_DEADLINE = Duration.ofMinutes(16);

	@Autowired
	OrderService orderService;

	@Autowired
	Orders orders;

	@Autowired
	JdbcClient jdbc;

	@Test
	void unpaidOrderIsCancelledAfterDeadlineAndStockReturns() {
		var sku = givenProduct(5);
		var order = placeReservedOrder(sku, 3);

		clock.advance(PAST_DEADLINE);
		orderService.cancelOverdueOrders();

		var cancelled = orders.get(order.id());
		assertThat(cancelled.status()).isEqualTo(OrderStatus.CANCELLED);
		assertThat(cancelled.statusReason()).isEqualTo(StatusReason.PAYMENT_TIMEOUT);
		assertThat(cancelled.paymentDueAt()).isNull();
		var level = inventory.level(sku).orElseThrow();
		assertThat(level.available()).isEqualTo(5);
		assertThat(level.reserved()).isZero();
	}

	@Test
	void paidOrderIsNotCancelled() {
		var order = placeReservedOrder(givenProduct(5), 3);
		orders.pay(order.id());

		clock.advance(PAST_DEADLINE);
		orderService.cancelOverdueOrders();

		assertThat(orders.get(order.id()).status()).isEqualTo(OrderStatus.PAID);
	}

	@Test
	void orderWithinDeadlineIsNotCancelled() {
		var order = placeReservedOrder(givenProduct(5), 3);

		clock.advance(Duration.ofMinutes(5));
		orderService.cancelOverdueOrders();

		assertThat(orders.get(order.id()).status()).isEqualTo(OrderStatus.RESERVED);
	}

	/** A broken order (here: its stock was tampered with) is logged and skipped; the rest still expire. */
	@Test
	void oneFailingOrderDoesNotStopTheOthersFromExpiring() {
		var brokenSku = givenProduct(5);
		var broken = placeReservedOrder(brokenSku, 1);
		var healthy = placeReservedOrder(givenProduct(5), 1);
		jdbc.sql("UPDATE stock_item SET reserved = 0 WHERE sku = :sku").param("sku", brokenSku).update();

		clock.advance(PAST_DEADLINE);
		orderService.cancelOverdueOrders();

		assertThat(orders.get(broken.id()).status()).isEqualTo(OrderStatus.RESERVED);
		assertThat(orders.get(healthy.id()).status()).isEqualTo(OrderStatus.CANCELLED);
		jdbc.sql("UPDATE stock_item SET reserved = 1 WHERE sku = :sku").param("sku", brokenSku).update();
		orderService.cancelOverdueOrders();
	}

	/**
	 * From the security audit: a whole batch of orders that cannot be cancelled, at the head of the
	 * queue, used to end the run before it reached anything behind them. Every run then stopped at
	 * the same place, and no order behind them ever expired.
	 */
	@Test
	void aFullBatchOfFailingOrdersDoesNotHideTheOrdersBehindIt() {
		var brokenSku = givenProduct(200);
		var broken = IntStream.range(0, 101)
			.mapToObj(i -> orders.place("alice", uniqueKey(), Map.of(brokenSku, 1)).order())
			.toList();
		clock.advance(Duration.ofSeconds(1));
		var healthy = placeReservedOrder(givenProduct(5), 1);
		jdbc.sql("UPDATE stock_item SET reserved = 0 WHERE sku = :sku").param("sku", brokenSku).update();

		clock.advance(PAST_DEADLINE);
		orderService.cancelOverdueOrders();

		assertThat(orders.get(healthy.id()).status()).isEqualTo(OrderStatus.CANCELLED);
		assertThat(orders.get(broken.getFirst().id()).status()).isEqualTo(OrderStatus.RESERVED);
		jdbc.sql("UPDATE stock_item SET reserved = 101 WHERE sku = :sku").param("sku", brokenSku).update();
		orderService.cancelOverdueOrders();
		assertThat(orders.get(broken.getLast().id()).status()).isEqualTo(OrderStatus.CANCELLED);
	}

	/**
	 * Customers pay at the very moment the job cancels. Whatever interleaving happens, each order
	 * must end either PAID or CANCELLED, and stock must match exactly.
	 */
	@RepeatedTest(3)
	@Timeout(value = 60, unit = SECONDS)
	void paymentRacingTheExpiryJobEndsPaidOrCancelledWithConsistentStock() throws Exception {
		int count = 20;
		var sku = givenProduct(count);
		var ids = IntStream.range(0, count).mapToObj(i -> placeReservedOrder(sku, 1).id()).toList();
		clock.advance(PAST_DEADLINE);

		var payments = new ArrayList<Callable<Integer>>();
		ids.forEach(id -> payments.add(() -> tryTransition(id, "pay").value()));
		var results = runSimultaneously(payments, List.of(() -> orderService.cancelOverdueOrders()));

		assertThat(results.subList(0, count)).isSubsetOf(200, 409);
		int paid = (int) ids.stream().filter(id -> orders.get(id).status() == OrderStatus.PAID).count();
		assertThat(ids).allSatisfy(id -> {
			var order = orders.get(id);
			assertThat(order.status()).isIn(OrderStatus.PAID, OrderStatus.CANCELLED);
			if (order.status() == OrderStatus.CANCELLED) {
				assertThat(order.statusReason()).isEqualTo(StatusReason.PAYMENT_TIMEOUT);
			}
		});
		var level = inventory.level(sku).orElseThrow();
		assertThat(level.reserved()).isEqualTo(paid);
		assertThat(level.available()).isEqualTo(count - paid);
		assertThat(inventory.movements(sku, 0, 500)).filteredOn(m -> m.type() == MovementType.RELEASED)
			.hasSize(count - paid);
	}

	/** Two app instances running the job at once must not release the same stock twice. */
	@Test
	@Timeout(value = 60, unit = SECONDS)
	void twoExpiryJobsAtOnceReleaseStockOnlyOnce() throws Exception {
		int count = 10;
		var sku = givenProduct(count);
		IntStream.range(0, count).forEach(i -> placeReservedOrder(sku, 1));
		clock.advance(PAST_DEADLINE);

		runSimultaneously(List.of(() -> orderService.cancelOverdueOrders(), () -> orderService.cancelOverdueOrders()),
				List.of());

		var level = inventory.level(sku).orElseThrow();
		assertThat(level.available()).isEqualTo(count);
		assertThat(level.reserved()).isZero();
		assertThat(inventory.movements(sku, 0, 500)).filteredOn(m -> m.type() == MovementType.RELEASED).hasSize(count);
	}

	/** Starts all tasks at the same instant; returns results in the order given (first list, then second). */
	private static List<Integer> runSimultaneously(List<Callable<Integer>> first, List<Callable<Integer>> second)
			throws Exception {
		var tasks = new ArrayList<>(first);
		tasks.addAll(second);
		var startGun = new CountDownLatch(1);
		List<Future<Integer>> futures = new ArrayList<>();
		try (var pool = Executors.newFixedThreadPool(tasks.size())) {
			for (var task : tasks) {
				futures.add(pool.submit(() -> {
					startGun.await();
					return task.call();
				}));
			}
			startGun.countDown();
		}
		var results = new ArrayList<Integer>();
		for (var future : futures) {
			results.add(future.get(30, SECONDS));
		}
		return results;
	}
}
