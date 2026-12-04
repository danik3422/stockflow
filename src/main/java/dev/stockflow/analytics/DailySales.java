package dev.stockflow.analytics;

import java.time.LocalDate;

/**
 * Units of one product per day, by what happened to them. Days are local to
 * {@code stockflow.analytics.zone}.
 *
 * @param ordered units in orders that reserved stock
 * @param rejected units in orders rejected for lack of stock: demand that could not be served
 * @param cancelled units released by cancellations that day
 * @param shipped units that left the warehouse that day
 */
public record DailySales(String sku, LocalDate day, int ordered, int rejected, int cancelled, int shipped) {
}
