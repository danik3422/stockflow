package dev.stockflow.orders.internal;

import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

import jakarta.persistence.LockModeType;
import org.springframework.data.domain.Limit;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Query;

interface OrderRepository extends JpaRepository<Order, UUID> {

	/** Name of the unique constraint that makes placement idempotent (see V11 migration). */
	String IDEMPOTENCY_KEY_CONSTRAINT = "orders_customer_idempotency_key_uk";

	Optional<Order> findByCustomerAndIdempotencyKey(String customer, String idempotencyKey);

	/**
	 * Loads an order and locks its row until the transaction ends. Every status change goes through
	 * this, so two concurrent changes (a payment and the expiry job, or two job instances) run one
	 * after the other and the second sees the first one's result before touching stock.
	 */
	@Lock(LockModeType.PESSIMISTIC_WRITE)
	@Query("select o from Order o where o.id = :id")
	Optional<Order> findByIdForUpdate(UUID id);

	/** Reserved orders whose payment deadline has passed, oldest deadline first. */
	@Query("""
			select o.id from Order o
			 where o.status = dev.stockflow.orders.OrderStatus.RESERVED and o.paymentDueAt < :now
			 order by o.paymentDueAt
			""")
	List<UUID> findOverdueReservations(Instant now, Limit limit);
}
