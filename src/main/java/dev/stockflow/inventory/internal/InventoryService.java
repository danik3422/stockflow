package dev.stockflow.inventory.internal;

import java.time.Clock;
import java.util.Comparator;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

import dev.stockflow.inventory.Inventory;
import dev.stockflow.inventory.MovementType;
import dev.stockflow.inventory.ReservationLine;
import dev.stockflow.inventory.SkuAlreadyExistsException;
import dev.stockflow.inventory.StockLevel;
import dev.stockflow.inventory.StockLimitExceededException;
import dev.stockflow.inventory.StockMovement;
import dev.stockflow.inventory.UnknownSkuException;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.util.Assert;

@Service
class InventoryService implements Inventory {

	private static final int MAX_SKU_LENGTH = 64;

	/** Rows are always locked in SKU order, so concurrent multi-line orders cannot deadlock. */
	private static final Comparator<ReservationLine> BY_SKU = Comparator.comparing(ReservationLine::sku);

	private final StockRepository stock;
	private final StockMovementRepository journal;
	private final Clock clock;

	InventoryService(StockRepository stock, StockMovementRepository journal, Clock clock) {
		this.stock = stock;
		this.journal = journal;
		this.clock = clock;
	}

	@Override
	@Transactional
	public StockLevel registerProduct(String sku, String name, int initialQuantity, int reorderPoint) {
		Assert.isTrue(sku != null && !sku.isBlank() && sku.length() <= MAX_SKU_LENGTH, "sku must be 1..64 characters");
		Assert.hasText(name, "name must not be blank");
		requireNonNegative(initialQuantity, "initialQuantity");
		requireNonNegative(reorderPoint, "reorderPoint");
		try {
			stock.insert(sku, name, initialQuantity, reorderPoint);
		}
		catch (DuplicateKeyException e) {
			throw new SkuAlreadyExistsException(sku);
		}
		if (initialQuantity > 0) {
			record(sku, MovementType.RECEIVED, initialQuantity, null);
		}
		return get(sku);
	}

	@Override
	@Transactional
	public StockLevel restock(String sku, int quantity) {
		requirePositive(quantity, "quantity");
		if (stock.addAvailable(sku, quantity) == 0) {
			requireKnown(sku);
			throw new StockLimitExceededException(sku);
		}
		record(sku, MovementType.RECEIVED, quantity, null);
		return get(sku);
	}

	@Override
	@Transactional
	public StockLevel changeReorderPoint(String sku, int reorderPoint) {
		requireNonNegative(reorderPoint, "reorderPoint");
		requireUpdated(stock.setReorderPoint(sku, reorderPoint), sku);
		return get(sku);
	}

	@Override
	@Transactional(readOnly = true)
	public Optional<StockLevel> level(String sku) {
		return stock.find(sku);
	}

	@Override
	@Transactional(readOnly = true)
	public List<StockLevel> levels() {
		return stock.findAll();
	}

	@Override
	@Transactional(readOnly = true)
	public List<StockLevel> lowStock() {
		return stock.findAtOrBelowReorderPoint();
	}

	@Override
	@Transactional(readOnly = true)
	public List<StockMovement> movements(String sku, long afterId, int limit) {
		requireKnown(sku);
		return journal.findBySku(sku, afterId, limit);
	}

	@Override
	@Transactional(propagation = Propagation.MANDATORY)
	public boolean tryReserve(UUID orderId, List<ReservationLine> lines) {
		var sorted = lines.stream().sorted(BY_SKU).toList();
		for (int i = 0; i < sorted.size(); i++) {
			var line = sorted.get(i);
			if (stock.reserve(line.sku(), line.quantity()) == 0) {
				requireKnown(line.sku());
				undoReservations(sorted.subList(0, i));
				return false;
			}
		}
		sorted.forEach(line -> record(line.sku(), MovementType.RESERVED, line.quantity(), orderId));
		return true;
	}

	@Override
	@Transactional(propagation = Propagation.MANDATORY)
	public void release(UUID orderId, List<ReservationLine> lines) {
		lines.stream().sorted(BY_SKU).forEach(line -> {
			requireUpdated(stock.unreserve(line.sku(), line.quantity()), line.sku());
			record(line.sku(), MovementType.RELEASED, line.quantity(), orderId);
		});
	}

	@Override
	@Transactional(propagation = Propagation.MANDATORY)
	public void commitShipment(UUID orderId, List<ReservationLine> lines) {
		lines.stream().sorted(BY_SKU).forEach(line -> {
			requireUpdated(stock.ship(line.sku(), line.quantity()), line.sku());
			record(line.sku(), MovementType.SHIPPED, line.quantity(), orderId);
		});
	}

	/** Rolls back a partial reservation. Not journaled: from the outside it never happened. */
	private void undoReservations(List<ReservationLine> reserved) {
		reserved.forEach(line -> stock.unreserve(line.sku(), line.quantity()));
	}

	private void record(String sku, MovementType type, int quantity, UUID orderId) {
		journal.insert(sku, type, quantity, orderId, clock.instant());
	}

	private StockLevel get(String sku) {
		return stock.find(sku).orElseThrow(() -> new UnknownSkuException(sku));
	}

	private void requireKnown(String sku) {
		if (!stock.exists(sku)) {
			throw new UnknownSkuException(sku);
		}
	}

	private static void requirePositive(int value, String name) {
		Assert.isTrue(value > 0, () -> name + " must be positive");
	}

	private static void requireNonNegative(int value, String name) {
		Assert.isTrue(value >= 0, () -> name + " must not be negative");
	}

	/**
	 * An UPDATE that touched no row means either an unknown SKU or a broken invariant (e.g.
	 * releasing more than is reserved). Fail loudly instead of journaling a change that did not happen.
	 */
	private void requireUpdated(int rowsUpdated, String sku) {
		if (rowsUpdated == 0) {
			requireKnown(sku);
			throw new IllegalStateException("Stock of " + sku + " does not allow this change");
		}
	}
}
