/**
 * Analytics module: a read model of sales per product and day, for dashboards and forecasts.
 * <p>
 * Fed by the {@code stockflow.orders} Kafka topic, not by in-process calls: it knows the orders
 * module only through the published event format and could be moved to its own service unchanged
 * (ADR 0005). It reads the inventory API only to generate demo history.
 */
@org.springframework.modulith.ApplicationModule(displayName = "Analytics", allowedDependencies = "inventory")
package dev.stockflow.analytics;
