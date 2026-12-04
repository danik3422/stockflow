package dev.stockflow.orders;

import java.util.Set;

/**
 * Order state machine. Every transition must be listed here; anything else is rejected.
 *
 * <pre>
 * NEW ──► RESERVED ──► PAID ──► SHIPPED
 *  │         │          │
 *  ▼         └──────────┴──► CANCELLED
 * REJECTED
 * </pre>
 */
public enum OrderStatus {

	NEW, RESERVED, REJECTED, PAID, SHIPPED, CANCELLED;

	public Set<OrderStatus> next() {
		return switch (this) {
			case NEW -> Set.of(RESERVED, REJECTED);
			case RESERVED -> Set.of(PAID, CANCELLED);
			case PAID -> Set.of(SHIPPED, CANCELLED);
			case REJECTED, SHIPPED, CANCELLED -> Set.of();
		};
	}

	public boolean canTransitionTo(OrderStatus target) {
		return next().contains(target);
	}

	public boolean holdsStock() {
		return this == RESERVED || this == PAID;
	}
}
