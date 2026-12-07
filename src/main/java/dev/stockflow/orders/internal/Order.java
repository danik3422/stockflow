package dev.stockflow.orders.internal;

import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

import dev.stockflow.orders.IllegalOrderTransitionException;
import dev.stockflow.orders.InvalidOrderException;
import dev.stockflow.orders.OrderLineView;
import dev.stockflow.orders.OrderStatus;
import dev.stockflow.orders.OrderStatusChanged;
import dev.stockflow.orders.OrderView;
import dev.stockflow.orders.StatusReason;
import jakarta.persistence.CollectionTable;
import jakarta.persistence.Column;
import jakarta.persistence.ElementCollection;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.Id;
import jakarta.persistence.JoinColumn;
import jakarta.persistence.Table;
import jakarta.persistence.Version;

/**
 * Order aggregate. Status only changes through the transition methods, which enforce the
 * {@link OrderStatus} state machine and return the event describing the change.
 * <p>
 * The idempotency key and request fingerprint live here, not in a separate table, so that the
 * unique index on the key and the order itself are written in the same INSERT.
 */
@Entity
@Table(name = "orders")
class Order {

	@Id
	private UUID id;

	/** Who placed the order: the caller's username. Idempotency keys are unique per customer. */
	@Column(nullable = false, updatable = false)
	private String customer;

	@Column(name = "idempotency_key", nullable = false, updatable = false)
	private String idempotencyKey;

	@Column(name = "request_hash", nullable = false, updatable = false)
	private String requestHash;

	@Enumerated(EnumType.STRING)
	@Column(nullable = false)
	private OrderStatus status;

	@Enumerated(EnumType.STRING)
	@Column(name = "status_reason")
	private StatusReason statusReason;

	/** Set only while RESERVED (enforced by a CHECK constraint). */
	@Column(name = "payment_due_at")
	private Instant paymentDueAt;

	@ElementCollection
	@CollectionTable(name = "order_line", joinColumns = @JoinColumn(name = "order_id"))
	private List<OrderLine> lines = new ArrayList<>();

	@Column(name = "created_at", nullable = false, updatable = false)
	private Instant createdAt;

	@Column(name = "updated_at", nullable = false)
	private Instant updatedAt;

	@Version
	private Long version;

	protected Order() {
	}

	static Order create(String customer, String idempotencyKey, String requestHash, List<OrderLine> lines, Instant now) {
		if (lines.isEmpty()) {
			throw new InvalidOrderException("Order must have at least one line");
		}
		var order = new Order();
		order.id = UUID.randomUUID();
		order.customer = customer;
		order.idempotencyKey = idempotencyKey;
		order.requestHash = requestHash;
		order.status = OrderStatus.NEW;
		order.lines.addAll(lines);
		order.createdAt = now;
		order.updatedAt = now;
		return order;
	}

	OrderStatusChanged reserve(Instant paymentDueAt, Instant now) {
		var event = moveTo(OrderStatus.RESERVED, null, now);
		this.paymentDueAt = paymentDueAt;
		return event;
	}

	OrderStatusChanged reject(StatusReason reason, Instant now) {
		return moveTo(OrderStatus.REJECTED, reason, now);
	}

	OrderStatusChanged pay(Instant now) {
		return moveTo(OrderStatus.PAID, null, now);
	}

	OrderStatusChanged ship(Instant now) {
		return moveTo(OrderStatus.SHIPPED, null, now);
	}

	OrderStatusChanged cancel(StatusReason reason, Instant now) {
		return moveTo(OrderStatus.CANCELLED, reason, now);
	}

	/** Applies a transition and clears the payment deadline; {@link #reserve} sets it again afterwards. */
	private OrderStatusChanged moveTo(OrderStatus target, StatusReason reason, Instant now) {
		if (!status.canTransitionTo(target)) {
			throw new IllegalOrderTransitionException(id, status, target);
		}
		var previous = status;
		status = target;
		statusReason = reason;
		paymentDueAt = null;
		updatedAt = now;
		return new OrderStatusChanged(id, previous, target, reason, lineViews(), now);
	}

	UUID id() {
		return id;
	}

	boolean placedBy(String customer) {
		return this.customer.equals(customer);
	}

	String requestHash() {
		return requestHash;
	}

	OrderStatus status() {
		return status;
	}

	List<OrderLine> lines() {
		return List.copyOf(lines);
	}

	OrderView toView() {
		return new OrderView(id, customer, status, statusReason, paymentDueAt, lineViews(), createdAt, updatedAt);
	}

	private List<OrderLineView> lineViews() {
		return lines.stream().map(OrderLine::toView).toList();
	}
}
