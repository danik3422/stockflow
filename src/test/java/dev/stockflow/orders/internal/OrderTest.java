package dev.stockflow.orders.internal;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.time.Duration;
import java.time.Instant;
import java.util.List;

import dev.stockflow.orders.IllegalOrderTransitionException;
import dev.stockflow.orders.InvalidOrderException;
import dev.stockflow.orders.OrderStatus;
import dev.stockflow.orders.StatusReason;
import org.junit.jupiter.api.Test;

/** The aggregate on its own, without Spring or a database. */
class OrderTest {

	private static final Instant NOW = Instant.parse("2026-12-04T10:00:00Z");
	private static final Instant DUE = NOW.plus(Duration.ofMinutes(15));

	private final Order order = Order.create("alice", "key", "hash", List.of(new OrderLine("SKU-1", 2)), NOW);

	@Test
	void newOrderStartsInNew() {
		assertThat(order.status()).isEqualTo(OrderStatus.NEW);
	}

	@Test
	void orderWithoutLinesIsInvalid() {
		assertThatThrownBy(() -> Order.create("alice", "key", "hash", List.of(), NOW)).isInstanceOf(InvalidOrderException.class);
	}

	@Test
	void transitionReturnsEventWithPreviousAndNewStatus() {
		var event = order.reserve(DUE, NOW);

		assertThat(event.orderId()).isEqualTo(order.id());
		assertThat(event.from()).isEqualTo(OrderStatus.NEW);
		assertThat(event.to()).isEqualTo(OrderStatus.RESERVED);
		assertThat(event.occurredAt()).isEqualTo(NOW);
		assertThat(event.lines()).hasSize(1);
	}

	@Test
	void reservingSetsPaymentDeadline() {
		order.reserve(DUE, NOW);

		assertThat(order.toView().paymentDueAt()).isEqualTo(DUE);
	}

	@Test
	void payingClearsPaymentDeadline() {
		order.reserve(DUE, NOW);

		order.pay(NOW);

		assertThat(order.toView().paymentDueAt()).isNull();
	}

	@Test
	void rejectionKeepsReasonInViewAndEvent() {
		var event = order.reject(StatusReason.INSUFFICIENT_STOCK, NOW);

		assertThat(event.reason()).isEqualTo(StatusReason.INSUFFICIENT_STOCK);
		assertThat(order.toView().statusReason()).isEqualTo(StatusReason.INSUFFICIENT_STOCK);
	}

	@Test
	void cannotShipBeforePayment() {
		order.reserve(DUE, NOW);

		assertThatThrownBy(() -> order.ship(NOW)).isInstanceOf(IllegalOrderTransitionException.class)
			.hasMessageContaining("RESERVED to SHIPPED");
	}

	@Test
	void cannotCancelTwice() {
		order.reserve(DUE, NOW);
		order.cancel(StatusReason.CUSTOMER_REQUEST, NOW);

		assertThatThrownBy(() -> order.cancel(StatusReason.CUSTOMER_REQUEST, NOW))
			.isInstanceOf(IllegalOrderTransitionException.class);
	}

	@Test
	void linesCannotBeModifiedFromOutside() {
		assertThatThrownBy(() -> order.lines().add(new OrderLine("X", 1)))
			.isInstanceOf(UnsupportedOperationException.class);
	}
}
