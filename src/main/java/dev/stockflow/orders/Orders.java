package dev.stockflow.orders;

import java.util.Map;
import java.util.UUID;

/** Public API of the orders module. */
public interface Orders {

	int MAX_IDEMPOTENCY_KEY_LENGTH = 100;

	int MAX_CUSTOMER_LENGTH = 100;

	/** Outcome of {@link #place}: the order plus whether it was an idempotent replay. */
	record Placement(OrderView order, boolean replayed) {
	}

	/**
	 * Places an order exactly once per customer and idempotency key, in its own transaction.
	 * <p>
	 * A repeated call by the same customer with the same key and the same lines returns the original
	 * order. Another customer using the same key places an order of their own. The result
	 * is either RESERVED (stock held, must be paid before {@link OrderView#paymentDueAt()}) or
	 * REJECTED (not enough stock).
	 *
	 * @param customer who places the order (the caller's username)
	 * @param quantitiesBySku requested quantity per SKU
	 * @throws IdempotencyKeyReuseException if the key was used for different lines
	 * @throws InvalidOrderException if the lines are empty or name an unknown SKU
	 */
	Placement place(String customer, String idempotencyKey, Map<String, Integer> quantitiesBySku);

	/** Any order; for staff. */
	OrderView get(UUID id);

	/**
	 * The customer's own order. Someone else's order is reported as not found, so ids of other
	 * customers' orders reveal nothing.
	 */
	OrderView getOwn(UUID id, String customer);

	OrderView pay(UUID id);

	OrderView ship(UUID id);

	/** Cancels a reserved or paid order and returns its stock; for staff. */
	OrderView cancel(UUID id);

	/** Like {@link #cancel}, for the customer's own order; someone else's is not found. */
	OrderView cancelOwn(UUID id, String customer);
}
