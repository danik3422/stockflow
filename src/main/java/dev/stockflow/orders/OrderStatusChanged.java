package dev.stockflow.orders;

import java.time.Instant;
import java.util.List;
import java.util.UUID;

import org.springframework.modulith.events.Externalized;

/**
 * Published on every status change. Stored in the outbox with the order's transaction and sent to
 * the {@code stockflow.orders} Kafka topic, keyed by order id so events of one order stay ordered.
 *
 * @param reason set when {@code to} is REJECTED or CANCELLED
 */
@Externalized("stockflow.orders::#{orderId()}")
public record OrderStatusChanged(UUID orderId, OrderStatus from, OrderStatus to, StatusReason reason,
		List<OrderLineView> lines, Instant occurredAt) {
}
