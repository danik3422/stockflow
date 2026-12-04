package dev.stockflow.inventory;

/** Snapshot of one SKU's stock. {@code available} can be sold; {@code reserved} is held by orders. */
public record StockLevel(String sku, String name, int available, int reserved) {
}
