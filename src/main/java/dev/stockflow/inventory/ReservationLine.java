package dev.stockflow.inventory;

public record ReservationLine(String sku, int quantity) {

	public ReservationLine {
		if (sku == null || sku.isBlank()) {
			throw new IllegalArgumentException("sku must not be blank");
		}
		if (quantity <= 0) {
			throw new IllegalArgumentException("quantity must be positive");
		}
	}
}
