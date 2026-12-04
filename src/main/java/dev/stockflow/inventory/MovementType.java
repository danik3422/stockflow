package dev.stockflow.inventory;

/** Why stock changed. Each value says which counters moved. */
public enum MovementType {

	/** Delivery from a supplier: available goes up. */
	RECEIVED,

	/** Held for an order: available goes down, reserved goes up. */
	RESERVED,

	/** Order cancelled: reserved goes down, available goes back up. */
	RELEASED,

	/** Left the warehouse: reserved goes down. */
	SHIPPED
}
