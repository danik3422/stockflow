package dev.stockflow.orders.internal;

import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

import dev.stockflow.orders.IllegalOrderTransitionException;
import dev.stockflow.orders.OrderLineView;
import dev.stockflow.orders.OrderStatus;
import dev.stockflow.orders.OrderView;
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

@Entity
@Table(name = "orders")
public class Order {

	@Id
	private UUID id;

	@Column(name = "idempotency_key", nullable = false, updatable = false)
	private String idempotencyKey;

	@Column(name = "request_hash", nullable = false, updatable = false)
	private String requestHash;

	@Enumerated(EnumType.STRING)
	@Column(nullable = false)
	private OrderStatus status;

	@Column(name = "rejection_reason")
	private String rejectionReason;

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

	public static Order create(String idempotencyKey, String requestHash, List<OrderLine> lines) {
		var order = new Order();
		order.id = UUID.randomUUID();
		order.idempotencyKey = idempotencyKey;
		order.requestHash = requestHash;
		order.status = OrderStatus.NEW;
		order.lines.addAll(lines);
		order.createdAt = Instant.now();
		order.updatedAt = order.createdAt;
		return order;
	}

	/** Moves the order to {@code target} or throws if the state machine forbids it. */
	public OrderStatus transitionTo(OrderStatus target) {
		if (!status.canTransitionTo(target)) {
			throw new IllegalOrderTransitionException(id, status, target);
		}
		var previous = status;
		status = target;
		updatedAt = Instant.now();
		return previous;
	}

	public OrderStatus reject(String reason) {
		rejectionReason = reason;
		return transitionTo(OrderStatus.REJECTED);
	}

	public UUID id() {
		return id;
	}

	public String requestHash() {
		return requestHash;
	}

	public OrderStatus status() {
		return status;
	}

	public List<OrderLine> lines() {
		return List.copyOf(lines);
	}

	public List<OrderLineView> lineViews() {
		return lines.stream().map(l -> new OrderLineView(l.sku(), l.quantity())).toList();
	}

	public OrderView toView() {
		return new OrderView(id, status, rejectionReason, lineViews(), createdAt, updatedAt);
	}
}
