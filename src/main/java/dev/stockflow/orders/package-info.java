/**
 * Orders module: order lifecycle (state machine), idempotent placement and domain events.
 * <p>
 * Depends on the inventory module's public API only. Events are written to the Spring Modulith
 * event publication registry in the same transaction as the order (transactional outbox) and
 * externalized to Kafka after commit.
 */
@org.springframework.modulith.ApplicationModule(displayName = "Orders", allowedDependencies = "inventory")
package dev.stockflow.orders;
