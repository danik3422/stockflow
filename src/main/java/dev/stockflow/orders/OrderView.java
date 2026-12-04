package dev.stockflow.orders;

import java.time.Instant;
import java.util.List;
import java.util.UUID;

/**
 * @param statusReason why the order was rejected or cancelled; null otherwise
 * @param paymentDueAt when a reserved order is cancelled if still unpaid; null in other states
 */
public record OrderView(UUID id, OrderStatus status, StatusReason statusReason, Instant paymentDueAt,
		List<OrderLineView> lines, Instant createdAt, Instant updatedAt) {
}
