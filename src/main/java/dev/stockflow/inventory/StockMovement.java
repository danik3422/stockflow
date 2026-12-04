package dev.stockflow.inventory;

import java.time.Instant;
import java.util.UUID;

/**
 * One entry in the append-only stock journal.
 *
 * @param id increasing sequence number, used as the paging cursor
 * @param orderId the order that caused the movement; null for deliveries
 */
public record StockMovement(long id, String sku, MovementType type, int quantity, UUID orderId, Instant occurredAt) {
}
