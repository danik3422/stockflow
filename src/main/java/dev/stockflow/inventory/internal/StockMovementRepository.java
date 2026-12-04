package dev.stockflow.inventory.internal;

import java.sql.Timestamp;
import java.time.Instant;
import java.util.List;
import java.util.UUID;

import dev.stockflow.inventory.MovementType;
import dev.stockflow.inventory.StockMovement;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

/** Append-only: movements are inserted and read, never updated or deleted. */
@Repository
class StockMovementRepository {

	private final JdbcClient jdbc;

	StockMovementRepository(JdbcClient jdbc) {
		this.jdbc = jdbc;
	}

	void insert(String sku, MovementType type, int quantity, UUID orderId, Instant occurredAt) {
		jdbc.sql("""
				INSERT INTO stock_movement (sku, type, quantity, order_id, occurred_at)
				VALUES (:sku, :type, :quantity, :orderId, :occurredAt)
				""")
			.param("sku", sku)
			.param("type", type.name())
			.param("quantity", quantity)
			.param("orderId", orderId)
			.param("occurredAt", Timestamp.from(occurredAt))
			.update();
	}

	/** Keyset paging: cheap at any depth thanks to the (sku, id) index. */
	List<StockMovement> findBySku(String sku, long afterId, int limit) {
		return jdbc.sql("""
				SELECT id, sku, type, quantity, order_id, occurred_at
				  FROM stock_movement
				 WHERE sku = :sku AND id > :afterId
				 ORDER BY id
				 LIMIT :limit
				""")
			.param("sku", sku)
			.param("afterId", afterId)
			.param("limit", limit)
			.query(StockMovement.class)
			.list();
	}
}
