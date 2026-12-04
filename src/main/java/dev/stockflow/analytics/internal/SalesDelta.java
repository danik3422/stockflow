package dev.stockflow.analytics.internal;

import java.util.Optional;

/** What one order line adds to a product's day, depending on the status the order moved to. */
record SalesDelta(int ordered, int rejected, int cancelled, int shipped) {

	/** Empty for statuses that do not change sales figures (NEW, PAID). */
	static Optional<SalesDelta> of(String status, int quantity) {
		return Optional.ofNullable(switch (status) {
			case "RESERVED" -> new SalesDelta(quantity, 0, 0, 0);
			case "REJECTED" -> new SalesDelta(0, quantity, 0, 0);
			case "CANCELLED" -> new SalesDelta(0, 0, quantity, 0);
			case "SHIPPED" -> new SalesDelta(0, 0, 0, quantity);
			default -> null;
		});
	}

	static boolean counts(String status) {
		return of(status, 1).isPresent();
	}
}
