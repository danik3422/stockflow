package dev.stockflow.analytics;

import java.time.LocalDate;
import java.util.List;

/**
 * Public API of the analytics module: sales history per product.
 * <p>
 * Eventually consistent: an order shows up here shortly after its event reaches Kafka.
 */
public interface Sales {

	/** Days with any activity for the SKU between {@code from} and {@code to} (inclusive), oldest first. */
	List<DailySales> daily(String sku, LocalDate from, LocalDate to);
}
