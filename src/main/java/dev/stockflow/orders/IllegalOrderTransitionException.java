package dev.stockflow.orders;

import java.util.UUID;

public class IllegalOrderTransitionException extends RuntimeException {

	public IllegalOrderTransitionException(UUID orderId, OrderStatus from, OrderStatus to) {
		super("Order %s cannot go from %s to %s".formatted(orderId, from, to));
	}
}
