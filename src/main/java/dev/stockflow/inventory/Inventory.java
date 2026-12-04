package dev.stockflow.inventory;

import java.util.Comparator;
import java.util.List;
import java.util.Optional;

import dev.stockflow.inventory.internal.StockRepository;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

/**
 * Public API of the inventory module.
 * <p>
 * Overselling is prevented by a single conditional UPDATE per line
 * ({@code ... WHERE available >= :qty}), so the check and the decrement are one atomic step in
 * PostgreSQL. A {@code CHECK (available >= 0)} constraint backs it up. See ADR 0003.
 */
@Service
public class Inventory {

	private final StockRepository stock;

	Inventory(StockRepository stock) {
		this.stock = stock;
	}

	@Transactional
	public StockLevel registerProduct(String sku, String name, int initialQuantity) {
		if (initialQuantity < 0) {
			throw new IllegalArgumentException("initialQuantity must not be negative");
		}
		stock.insert(sku, name, initialQuantity);
		return level(sku).orElseThrow();
	}

	@Transactional
	public StockLevel restock(String sku, int quantity) {
		if (quantity <= 0) {
			throw new IllegalArgumentException("quantity must be positive");
		}
		if (stock.addAvailable(sku, quantity) == 0) {
			throw new UnknownSkuException(sku);
		}
		return level(sku).orElseThrow();
	}

	@Transactional(readOnly = true)
	public Optional<StockLevel> level(String sku) {
		return stock.find(sku);
	}

	@Transactional(readOnly = true)
	public List<StockLevel> levels() {
		return stock.findAll();
	}

	/**
	 * Reserves every line or nothing. Must run inside the caller's transaction so the reservation
	 * commits or rolls back together with the order.
	 * <p>
	 * Lines are processed in SKU order so two concurrent multi-line orders lock rows in the same
	 * order and cannot deadlock.
	 *
	 * @return {@code true} if all lines were reserved, {@code false} if any SKU lacked stock (in
	 * which case lines reserved so far are released again)
	 */
	@Transactional(propagation = Propagation.MANDATORY)
	public boolean tryReserve(List<ReservationLine> lines) {
		var sorted = lines.stream().sorted(Comparator.comparing(ReservationLine::sku)).toList();
		for (int i = 0; i < sorted.size(); i++) {
			var line = sorted.get(i);
			if (stock.reserve(line.sku(), line.quantity()) == 0) {
				if (stock.find(line.sku()).isEmpty()) {
					throw new UnknownSkuException(line.sku());
				}
				sorted.subList(0, i).forEach(done -> stock.unreserve(done.sku(), done.quantity()));
				return false;
			}
		}
		return true;
	}

	/** Returns reserved units to available stock (order cancelled). */
	@Transactional(propagation = Propagation.MANDATORY)
	public void release(List<ReservationLine> lines) {
		lines.stream()
			.sorted(Comparator.comparing(ReservationLine::sku))
			.forEach(line -> stock.unreserve(line.sku(), line.quantity()));
	}

	/** Reserved units leave the warehouse (order shipped). */
	@Transactional(propagation = Propagation.MANDATORY)
	public void commitShipment(List<ReservationLine> lines) {
		lines.stream()
			.sorted(Comparator.comparing(ReservationLine::sku))
			.forEach(line -> stock.ship(line.sku(), line.quantity()));
	}
}
