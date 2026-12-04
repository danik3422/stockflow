package dev.stockflow.inventory;

/**
 * Snapshot of one SKU's stock. {@code available} can be sold; {@code reserved} is held by orders.
 * When {@code available} drops to {@code reorderPoint} or below, the product should be reordered.
 */
public record StockLevel(String sku, String name, int available, int reserved, int reorderPoint) {
}
