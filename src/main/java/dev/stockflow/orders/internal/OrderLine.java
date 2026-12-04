package dev.stockflow.orders.internal;

import dev.stockflow.inventory.ReservationLine;
import dev.stockflow.orders.InvalidOrderException;
import dev.stockflow.orders.OrderLineView;
import jakarta.persistence.Embeddable;

@Embeddable
record OrderLine(String sku, int quantity) {

	static final int MAX_SKU_LENGTH = 64;

	OrderLine {
		if (sku == null || sku.isBlank() || sku.length() > MAX_SKU_LENGTH) {
			throw new InvalidOrderException("SKU must be 1.." + MAX_SKU_LENGTH + " characters");
		}
		if (quantity <= 0) {
			throw new InvalidOrderException("Quantity of " + sku + " must be positive");
		}
	}

	ReservationLine toReservation() {
		return new ReservationLine(sku, quantity);
	}

	OrderLineView toView() {
		return new OrderLineView(sku, quantity);
	}
}
