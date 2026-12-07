package dev.stockflow.inventory;

import java.util.List;
import java.util.Optional;
import java.util.UUID;

/**
 * Public API of the inventory module: the only way to read or change stock.
 * <p>
 * Overselling is impossible by construction: a reservation is one conditional UPDATE per line
 * ({@code ... WHERE available >= :qty}), backed by a {@code CHECK (available >= 0)}. Every change is
 * written to the stock journal in the same transaction. See ADR 0003.
 * <p>
 * Arguments are checked: quantities must be positive (reorder points and initial stock may be
 * zero) and SKUs at most 64 characters. Violations throw {@link IllegalArgumentException}; the
 * REST layer validates requests before they get here.
 */
public interface Inventory {

	/**
	 * Most units (available plus reserved) one product may hold. Far above any real warehouse, and
	 * far enough below the int range that moving stock between available and reserved can never
	 * overflow. Enforced by a CHECK constraint (V12).
	 */
	int MAX_STOCK_PER_SKU = 1_000_000_000;

	/**
	 * Letters, digits, dot, dash and underscore, starting with a letter or digit. SKUs end up in
	 * request fingerprints, URLs, Kafka events and prompts; none of them needs anything else.
	 */
	String SKU_PATTERN = "[A-Za-z0-9][A-Za-z0-9._-]*";

	/** @throws SkuAlreadyExistsException if the SKU is already registered */
	StockLevel registerProduct(String sku, String name, int initialQuantity, int reorderPoint);

	/**
	 * Adds a supplier delivery to available stock.
	 *
	 * @throws StockLimitExceededException if the product would hold more than {@link #MAX_STOCK_PER_SKU}
	 */
	StockLevel restock(String sku, int quantity);

	StockLevel changeReorderPoint(String sku, int reorderPoint);

	Optional<StockLevel> level(String sku);

	List<StockLevel> levels();

	/** Products whose available stock is at or below their reorder point. */
	List<StockLevel> lowStock();

	/**
	 * One page of a SKU's stock journal, oldest first.
	 *
	 * @param afterId return movements with a larger id (0 for the first page)
	 */
	List<StockMovement> movements(String sku, long afterId, int limit);

	/**
	 * Reserves every line or nothing, inside the caller's transaction.
	 *
	 * @return {@code false} if any SKU lacks stock; nothing is reserved in that case
	 * @throws UnknownSkuException if a SKU does not exist
	 */
	boolean tryReserve(UUID orderId, List<ReservationLine> lines);

	/** Returns reserved units to available stock (order cancelled). Runs in the caller's transaction. */
	void release(UUID orderId, List<ReservationLine> lines);

	/** Reserved units leave the warehouse (order shipped). Runs in the caller's transaction. */
	void commitShipment(UUID orderId, List<ReservationLine> lines);
}
