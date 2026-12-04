package dev.stockflow.orders;

import java.util.Map;
import java.util.UUID;

/** Public API of the orders module. */
public interface Orders {

	int MAX_IDEMPOTENCY_KEY_LENGTH = 100;

	/** Outcome of {@link #place}: the order plus whether it was an idempotent replay. */
	record Placement(OrderView order, boolean replayed) {
	}

	/**
	 * Places an order exactly once per idempotency key, in its own transaction.
	 * <p>
	 * A repeated call with the same key and the same lines returns the original order. The result
	 * is either RESERVED (stock held, must be paid before {@link OrderView#paymentDueAt()}) or
	 * REJECTED (not enough stock).
	 *
	 * @param quantitiesBySku requested quantity per SKU
	 * @throws IdempotencyKeyReuseException if the key was used for different lines
	 * @throws InvalidOrderException if the lines are empty or name an unknown SKU
	 */
	Placement place(String idempotencyKey, Map<String, Integer> quantitiesBySku);

	OrderView get(UUID id);

	OrderView pay(UUID id);

	OrderView ship(UUID id);

	/** Cancels a reserved or paid order and returns its stock. */
	OrderView cancel(UUID id);
}
