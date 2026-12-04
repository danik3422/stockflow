package dev.stockflow.orders;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Instant;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.UUID;

import dev.stockflow.inventory.Inventory;
import dev.stockflow.inventory.ReservationLine;
import dev.stockflow.orders.internal.Order;
import dev.stockflow.orders.internal.OrderLine;
import dev.stockflow.orders.internal.OrderRepository;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionTemplate;

/** Public API of the orders module. */
@Service
public class Orders {

	/** Outcome of {@link #place}: the order plus whether it was an idempotent replay. */
	public record Placement(OrderView order, boolean replayed) {
	}

	private final OrderRepository orders;
	private final Inventory inventory;
	private final ApplicationEventPublisher events;
	private final TransactionTemplate tx;

	Orders(OrderRepository orders, Inventory inventory, ApplicationEventPublisher events, TransactionTemplate tx) {
		this.orders = orders;
		this.inventory = inventory;
		this.events = events;
		this.tx = tx;
	}

	/**
	 * Places an order exactly once per idempotency key.
	 * <p>
	 * The order row, the stock reservation and the outbox entry commit in one transaction. If two
	 * requests with the same key race, the unique index on {@code idempotency_key} lets one win; the
	 * loser rolls back and returns the winner's order.
	 */
	public Placement place(String idempotencyKey, Map<String, Integer> requestedLines) {
		if (idempotencyKey == null || idempotencyKey.isBlank() || idempotencyKey.length() > 100) {
			throw new IllegalArgumentException("Idempotency-Key must be 1..100 characters");
		}
		if (requestedLines.isEmpty()) {
			throw new IllegalArgumentException("Order must have at least one line");
		}
		var lines = new TreeMap<>(requestedLines).entrySet()
			.stream()
			.map(e -> new OrderLine(e.getKey(), e.getValue()))
			.toList();
		var hash = hash(lines);
		try {
			return tx.execute(status -> placeInTransaction(idempotencyKey, hash, lines));
		}
		catch (DataIntegrityViolationException raceLost) {
			return tx.execute(status -> orders.findByIdempotencyKey(idempotencyKey)
				.map(existing -> replay(existing, idempotencyKey, hash))
				.orElseThrow(() -> raceLost));
		}
	}

	private Placement placeInTransaction(String key, String hash, List<OrderLine> lines) {
		var existing = orders.findByIdempotencyKey(key);
		if (existing.isPresent()) {
			return replay(existing.get(), key, hash);
		}
		var order = orders.saveAndFlush(Order.create(key, hash, lines));
		var reserved = inventory.tryReserve(toReservation(lines));
		var from = reserved ? order.transitionTo(OrderStatus.RESERVED) : order.reject("INSUFFICIENT_STOCK");
		publish(order, from);
		return new Placement(order.toView(), false);
	}

	private Placement replay(Order existing, String key, String hash) {
		if (!existing.requestHash().equals(hash)) {
			throw new IdempotencyKeyReuseException(key);
		}
		return new Placement(existing.toView(), true);
	}

	@Transactional(readOnly = true)
	public OrderView get(UUID id) {
		return load(id).toView();
	}

	@Transactional
	public OrderView pay(UUID id) {
		var order = load(id);
		publish(order, order.transitionTo(OrderStatus.PAID));
		return order.toView();
	}

	@Transactional
	public OrderView ship(UUID id) {
		var order = load(id);
		var from = order.transitionTo(OrderStatus.SHIPPED);
		inventory.commitShipment(toReservation(order.lines()));
		publish(order, from);
		return order.toView();
	}

	@Transactional
	public OrderView cancel(UUID id) {
		var order = load(id);
		var from = order.transitionTo(OrderStatus.CANCELLED);
		if (from.holdsStock()) {
			inventory.release(toReservation(order.lines()));
		}
		publish(order, from);
		return order.toView();
	}

	private Order load(UUID id) {
		return orders.findById(id).orElseThrow(() -> new OrderNotFoundException(id));
	}

	private void publish(Order order, OrderStatus from) {
		events.publishEvent(new OrderStatusChanged(order.id(), from, order.status(), order.lineViews(), Instant.now()));
	}

	private static List<ReservationLine> toReservation(List<OrderLine> lines) {
		return lines.stream().map(l -> new ReservationLine(l.sku(), l.quantity())).toList();
	}

	private static String hash(List<OrderLine> sortedLines) {
		try {
			var digest = MessageDigest.getInstance("SHA-256");
			sortedLines.forEach(l -> digest.update((l.sku() + ':' + l.quantity() + ';').getBytes(StandardCharsets.UTF_8)));
			return HexFormat.of().formatHex(digest.digest());
		}
		catch (NoSuchAlgorithmException e) {
			throw new IllegalStateException(e);
		}
	}
}
