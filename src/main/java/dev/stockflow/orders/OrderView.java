package dev.stockflow.orders;

import java.time.Instant;
import java.util.List;
import java.util.UUID;

public record OrderView(UUID id, OrderStatus status, String rejectionReason, List<OrderLineView> lines,
		Instant createdAt, Instant updatedAt) {
}
