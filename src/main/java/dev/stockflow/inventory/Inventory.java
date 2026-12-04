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

	/** @throws SkuAlreadyExistsException if the SKU is already registered */
	StockLevel registerProduct(String sku, String name, int initialQuantity, int reorderPoint);

	/** Adds a supplier delivery to available stock. */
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
