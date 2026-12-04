/**
 * Inventory module: owns stock levels and the only code path that may change them.
 * <p>
 * Public API: {@link dev.stockflow.inventory.Inventory}. Everything in {@code internal} is hidden
 * from other modules (verified by Spring Modulith in {@code ModularityTests}).
 */
@org.springframework.modulith.ApplicationModule(displayName = "Inventory")
package dev.stockflow.inventory;
