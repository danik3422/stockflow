package dev.stockflow.orders.internal;

import java.time.Clock;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.UUID;
import java.util.regex.Pattern;

import dev.stockflow.inventory.Inventory;
import dev.stockflow.inventory.ReservationLine;
import dev.stockflow.inventory.UnknownSkuException;
import dev.stockflow.orders.IdempotencyKeyReuseException;
import dev.stockflow.orders.IllegalOrderTransitionException;
import dev.stockflow.orders.InvalidOrderException;
import dev.stockflow.orders.OrderNotFoundException;
import dev.stockflow.orders.OrderView;
import dev.stockflow.orders.Orders;
import dev.stockflow.orders.StatusReason;
import org.hibernate.exception.ConstraintViolationException;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.data.domain.Limit;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.util.Assert;

@Service
class OrderService implements Orders {

	private static final Logger log = LoggerFactory.getLogger(OrderService.class);

	private static final Pattern SKU = Pattern.compile(Inventory.SKU_PATTERN);

	private final OrderRepository orders;
	private final Inventory inventory;
	private final ApplicationEventPublisher events;
	private final OrderProperties properties;
	private final Clock clock;
	private final TransactionTemplate transaction;

	OrderService(OrderRepository orders, Inventory inventory, ApplicationEventPublisher events,
			OrderProperties properties, Clock clock, TransactionTemplate transaction) {
		this.orders = orders;
		this.inventory = inventory;
		this.events = events;
		this.properties = properties;
		this.clock = clock;
		this.transaction = transaction;
	}

	/**
	 * The order row, the stock reservation and the outbox entry commit in one transaction. If two
	 * requests with the same key race, the unique index lets one INSERT win; the other fails before
	 * touching stock and answers with the winner's order.
	 * <p>
	 * Runs its own transactions, so it must not be called inside one: the retry needs a fresh
	 * transaction after the first attempt failed.
	 */
	@Override
	public Placement place(String customer, String idempotencyKey, Map<String, Integer> quantitiesBySku) {
		Assert.state(!TransactionSynchronizationManager.isActualTransactionActive(),
				"place() manages its own transactions and must not be called inside one");
		Assert.isTrue(customer != null && !customer.isBlank() && customer.length() <= Orders.MAX_CUSTOMER_LENGTH,
				"customer must be 1.." + Orders.MAX_CUSTOMER_LENGTH + " characters");
		requireValidKey(idempotencyKey);
		var lines = normalize(quantitiesBySku);
		var fingerprint = RequestFingerprint.of(lines);
		try {
			return transaction.execute(status -> placeOnce(customer, idempotencyKey, fingerprint, lines));
		}
		catch (DataIntegrityViolationException e) {
			if (!violates(e, OrderRepository.IDEMPOTENCY_KEY_CONSTRAINT)) {
				throw e;
			}
			return transaction.execute(
					status -> replay(findRaceWinner(customer, idempotencyKey), idempotencyKey, fingerprint));
		}
		catch (UnknownSkuException e) {
			throw new InvalidOrderException(e.getMessage());
		}
	}

	@Override
	@Transactional(readOnly = true)
	public OrderView get(UUID id) {
		return orders.findById(id).map(Order::toView).orElseThrow(() -> new OrderNotFoundException(id));
	}

	@Override
	@Transactional(readOnly = true)
	public OrderView getOwn(UUID id, String customer) {
		return orders.findById(id)
			.filter(order -> order.placedBy(customer))
			.map(Order::toView)
			.orElseThrow(() -> new OrderNotFoundException(id));
	}

	@Override
	@Transactional
	public OrderView pay(UUID id) {
		var order = lockForChange(id);
		events.publishEvent(order.pay(clock.instant()));
		return order.toView();
	}

	@Override
	@Transactional
	public OrderView ship(UUID id) {
		var order = lockForChange(id);
		var event = order.ship(clock.instant());
		inventory.commitShipment(order.id(), reservationOf(order));
		events.publishEvent(event);
		return order.toView();
	}

	@Override
	@Transactional
	public OrderView cancel(UUID id) {
		return cancelAndRelease(lockForChange(id), StatusReason.CUSTOMER_REQUEST);
	}

	@Override
	@Transactional
	public OrderView cancelOwn(UUID id, String customer) {
		var order = lockForChange(id);
		if (!order.placedBy(customer)) {
			throw new OrderNotFoundException(id);
		}
		return cancelAndRelease(order, StatusReason.CUSTOMER_REQUEST);
	}

	/**
	 * Cancels every reserved order whose payment deadline has passed, one transaction per order, in
	 * one pass over them by (deadline, id). An order paid or cancelled in the meantime is skipped: the
	 * row lock makes the job see the new status and the transition is refused. An order that fails
	 * is logged and passed over, so it cannot hold up the orders behind it; the next run tries it again.
	 *
	 * @return number of orders cancelled
	 */
	int cancelOverdueOrders() {
		var now = clock.instant();
		var afterDue = Instant.EPOCH; // before any deadline; also within PostgreSQL's timestamp range
		var afterId = new UUID(0, 0);
		int total = 0;
		while (true) {
			var batch = orders.findOverdueReservations(now, afterDue, afterId, Limit.of(properties.expiryBatchSize()));
			total += cancelEachOverdue(batch.stream().map(OrderRepository.Overdue::id).toList());
			if (batch.size() < properties.expiryBatchSize()) {
				return total;
			}
			var last = batch.getLast();
			afterDue = last.paymentDueAt();
			afterId = last.id();
		}
	}

	private int cancelEachOverdue(List<UUID> ids) {
		int cancelled = 0;
		for (var id : ids) {
			try {
				transaction.executeWithoutResult(status -> cancelAndRelease(lockForChange(id), StatusReason.PAYMENT_TIMEOUT));
				cancelled++;
			}
			catch (IllegalOrderTransitionException changedMeanwhile) {
				// Paid or cancelled between the query and the lock: the other side won, nothing to do.
			}
			catch (RuntimeException e) {
				log.error("Could not cancel overdue order {}", id, e);
			}
		}
		return cancelled;
	}

	private Placement placeOnce(String customer, String key, String fingerprint, List<OrderLine> lines) {
		var existing = orders.findByCustomerAndIdempotencyKey(customer, key);
		if (existing.isPresent()) {
			return replay(existing.get(), key, fingerprint);
		}
		var now = clock.instant();
		var order = orders.saveAndFlush(Order.create(customer, key, fingerprint, lines, now));
		var event = inventory.tryReserve(order.id(), reservationOf(order))
				? order.reserve(now.plus(properties.paymentTimeout()), now)
				: order.reject(StatusReason.INSUFFICIENT_STOCK, now);
		events.publishEvent(event);
		return new Placement(order.toView(), false);
	}

	private Order findRaceWinner(String customer, String key) {
		return orders.findByCustomerAndIdempotencyKey(customer, key)
			.orElseThrow(() -> new IllegalStateException("Idempotency key clashed but no order holds it: " + key));
	}

	private Placement replay(Order existing, String key, String fingerprint) {
		if (!existing.requestHash().equals(fingerprint)) {
			throw new IdempotencyKeyReuseException(key);
		}
		return new Placement(existing.toView(), true);
	}

	private OrderView cancelAndRelease(Order order, StatusReason reason) {
		var event = order.cancel(reason, clock.instant());
		if (event.from().holdsStock()) {
			inventory.release(order.id(), reservationOf(order));
		}
		events.publishEvent(event);
		return order.toView();
	}

	/** Loads the order for a status change, locking its row (see {@link OrderRepository#findByIdForUpdate}). */
	private Order lockForChange(UUID id) {
		return orders.findByIdForUpdate(id).orElseThrow(() -> new OrderNotFoundException(id));
	}

	private static List<ReservationLine> reservationOf(Order order) {
		return order.lines().stream().map(OrderLine::toReservation).toList();
	}

	/** One line per SKU, sorted by SKU, so equal requests always produce the same fingerprint. */
	private static List<OrderLine> normalize(Map<String, Integer> quantitiesBySku) {
		quantitiesBySku.keySet().forEach(sku -> {
			if (sku == null || !SKU.matcher(sku).matches()) {
				throw new InvalidOrderException("Invalid SKU: use letters, digits, '.', '-' and '_'");
			}
		});
		return new TreeMap<>(quantitiesBySku).entrySet()
			.stream()
			.map(entry -> new OrderLine(entry.getKey(), entry.getValue()))
			.toList();
	}

	private static void requireValidKey(String key) {
		if (key == null || key.isBlank() || key.length() > Orders.MAX_IDEMPOTENCY_KEY_LENGTH) {
			throw new InvalidOrderException("Idempotency-Key must be 1.." + Orders.MAX_IDEMPOTENCY_KEY_LENGTH + " characters");
		}
	}

	private static boolean violates(DataIntegrityViolationException e, String constraint) {
		for (Throwable cause = e; cause != null; cause = cause.getCause()) {
			if (cause instanceof ConstraintViolationException violation) {
				return constraint.equalsIgnoreCase(violation.getConstraintName());
			}
		}
		return false;
	}
}
