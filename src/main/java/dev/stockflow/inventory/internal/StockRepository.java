package dev.stockflow.inventory.internal;

import java.util.List;
import java.util.Optional;

import dev.stockflow.inventory.Inventory;
import dev.stockflow.inventory.StockLevel;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

/**
 * Plain SQL on purpose: the oversell guarantee lives in these statements, so they stay visible.
 * Every UPDATE returns the number of rows it changed: 0 means the SKU is unknown or the condition
 * in its WHERE clause did not hold.
 */
@Repository
class StockRepository {

	private static final String SELECT = "SELECT sku, name, available, reserved, reorder_point FROM stock_item";

	private final JdbcClient jdbc;

	StockRepository(JdbcClient jdbc) {
		this.jdbc = jdbc;
	}

	void insert(String sku, String name, int available, int reorderPoint) {
		jdbc.sql("""
				INSERT INTO stock_item (sku, name, available, reserved, reorder_point)
				VALUES (:sku, :name, :available, 0, :reorderPoint)
				""")
			.param("sku", sku)
			.param("name", name)
			.param("available", available)
			.param("reorderPoint", reorderPoint)
			.update();
	}

	boolean exists(String sku) {
		return jdbc.sql("SELECT EXISTS (SELECT 1 FROM stock_item WHERE sku = :sku)")
			.param("sku", sku)
			.query(Boolean.class)
			.single();
	}

	Optional<StockLevel> find(String sku) {
		return jdbc.sql(SELECT + " WHERE sku = :sku").param("sku", sku).query(StockLevel.class).optional();
	}

	List<StockLevel> findAll() {
		return jdbc.sql(SELECT + " ORDER BY sku").query(StockLevel.class).list();
	}

	List<StockLevel> findAtOrBelowReorderPoint() {
		return jdbc.sql(SELECT + " WHERE reorder_point > 0 AND available <= reorder_point ORDER BY available, sku")
			.query(StockLevel.class)
			.list();
	}

	/** Returns 0 if the SKU is unknown or the delivery would exceed {@link Inventory#MAX_STOCK_PER_SKU}. */
	int addAvailable(String sku, int quantity) {
		return jdbc.sql("""
				UPDATE stock_item SET available = available + :q
				 WHERE sku = :sku AND available::bigint + reserved + :q <= :max
				""")
			.param("q", quantity)
			.param("max", Inventory.MAX_STOCK_PER_SKU)
			.param("sku", sku)
			.update();
	}

	int setReorderPoint(String sku, int reorderPoint) {
		return jdbc.sql("UPDATE stock_item SET reorder_point = :rp WHERE sku = :sku")
			.param("rp", reorderPoint)
			.param("sku", sku)
			.update();
	}

	/** The atomic check-and-reserve. Returns 0 when there is not enough available stock. */
	int reserve(String sku, int quantity) {
		return jdbc.sql("""
				UPDATE stock_item
				   SET available = available - :q, reserved = reserved + :q
				 WHERE sku = :sku AND available >= :q
				""")
			.param("q", quantity)
			.param("sku", sku)
			.update();
	}

	int unreserve(String sku, int quantity) {
		return jdbc.sql("""
				UPDATE stock_item
				   SET available = available + :q, reserved = reserved - :q
				 WHERE sku = :sku AND reserved >= :q
				""")
			.param("q", quantity)
			.param("sku", sku)
			.update();
	}

	int ship(String sku, int quantity) {
		return jdbc.sql("UPDATE stock_item SET reserved = reserved - :q WHERE sku = :sku AND reserved >= :q")
			.param("q", quantity)
			.param("sku", sku)
			.update();
	}
}
