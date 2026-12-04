package dev.stockflow.orders;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Duration;
import java.util.Map;

import dev.stockflow.IntegrationTest;
import dev.stockflow.inventory.MovementType;
import dev.stockflow.inventory.StockMovement;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;

class OrderLifecycleIT extends IntegrationTest {

	@Test
	void reservePayShipMovesStockOutOfWarehouse() {
		var sku = givenProduct(10);
		var order = placeReservedOrder(sku, 4);

		assertThat(transition(order.id(), "pay").status()).isEqualTo(OrderStatus.PAID);
		assertThat(transition(order.id(), "ship").status()).isEqualTo(OrderStatus.SHIPPED);

		var level = inventory.level(sku).orElseThrow();
		assertThat(level.available()).isEqualTo(6);
		assertThat(level.reserved()).isZero();
	}

	@Test
	void cancellingReservedOrderReturnsStock() {
		var sku = givenProduct(10);
		var order = placeReservedOrder(sku, 4);

		var cancelled = transition(order.id(), "cancel");

		assertThat(cancelled.status()).isEqualTo(OrderStatus.CANCELLED);
		assertThat(cancelled.statusReason()).isEqualTo(StatusReason.CUSTOMER_REQUEST);
		assertThat(inventory.level(sku).orElseThrow().available()).isEqualTo(10);
	}

	@Test
	void cancellingPaidOrderReturnsStockAndJournalsRelease() {
		var sku = givenProduct(10);
		var order = placeReservedOrder(sku, 4);
		transition(order.id(), "pay");

		transition(order.id(), "cancel");

		var level = inventory.level(sku).orElseThrow();
		assertThat(level.available()).isEqualTo(10);
		assertThat(level.reserved()).isZero();
		assertThat(inventory.movements(sku, 0, 100)).extracting(StockMovement::type).endsWith(MovementType.RELEASED);
	}

	@Test
	void shippingUnpaidOrderIsConflict() {
		var order = placeReservedOrder(givenProduct(10), 1);

		assertThat(tryTransition(order.id(), "ship")).isEqualTo(HttpStatus.CONFLICT);
	}

	@Test
	void cancellingRejectedOrderIsConflictAndLeavesStockAlone() {
		var sku = givenProduct(1);
		var rejected = placeOrder(uniqueKey(), Map.of(sku, 5)).getBody();

		assertThat(tryTransition(rejected.id(), "cancel")).isEqualTo(HttpStatus.CONFLICT);
		assertThat(inventory.level(sku).orElseThrow().available()).isEqualTo(1);
	}

	@Test
	void reservedOrderGetsPaymentDeadline() {
		var order = placeReservedOrder(givenProduct(5), 1);

		assertThat(order.paymentDueAt()).isEqualTo(order.createdAt().plus(Duration.ofMinutes(15)));
	}
}
