package dev.stockflow.inventory.internal;

import java.util.List;
import java.util.Optional;

import dev.stockflow.inventory.StockLevel;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

/** Plain SQL on purpose: the oversell guarantee lives in these statements, so they stay visible. */
@Repository
public class StockRepository {

	private static final String SELECT = "SELECT sku, name, available, reserved FROM stock_item";

	private final JdbcClient jdbc;

	StockRepository(JdbcClient jdbc) {
		this.jdbc = jdbc;
	}

	public void insert(String sku, String name, int available) {
		jdbc.sql("INSERT INTO stock_item (sku, name, available, reserved) VALUES (:sku, :name, :available, 0)")
			.param("sku", sku)
			.param("name", name)
			.param("available", available)
			.update();
	}

	public Optional<StockLevel> find(String sku) {
		return jdbc.sql(SELECT + " WHERE sku = :sku").param("sku", sku).query(StockLevel.class).optional();
	}

	public List<StockLevel> findAll() {
		return jdbc.sql(SELECT + " ORDER BY sku").query(StockLevel.class).list();
	}

	public int addAvailable(String sku, int quantity) {
		return jdbc.sql("UPDATE stock_item SET available = available + :q, version = version + 1 WHERE sku = :sku")
			.param("q", quantity)
			.param("sku", sku)
			.update();
	}

	/** Atomic check-and-decrement. Returns 0 when stock is insufficient (or the SKU is unknown). */
	public int reserve(String sku, int quantity) {
		return jdbc.sql("""
				UPDATE stock_item
				   SET available = available - :q, reserved = reserved + :q, version = version + 1
				 WHERE sku = :sku AND available >= :q
				""")
			.param("q", quantity)
			.param("sku", sku)
			.update();
	}

	public void unreserve(String sku, int quantity) {
		jdbc.sql("""
				UPDATE stock_item
				   SET available = available + :q, reserved = reserved - :q, version = version + 1
				 WHERE sku = :sku
				""")
			.param("q", quantity)
			.param("sku", sku)
			.update();
	}

	public void ship(String sku, int quantity) {
		jdbc.sql("UPDATE stock_item SET reserved = reserved - :q, version = version + 1 WHERE sku = :sku")
			.param("q", quantity)
			.param("sku", sku)
			.update();
	}
}
