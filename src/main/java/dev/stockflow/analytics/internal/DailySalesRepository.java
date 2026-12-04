package dev.stockflow.analytics.internal;

import java.sql.Timestamp;
import java.time.Instant;
import java.time.LocalDate;
import java.util.List;
import java.util.UUID;

import dev.stockflow.analytics.DailySales;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

@Repository
class DailySalesRepository {

	private static final String COLUMNS = "sku, day, units_ordered, units_rejected, units_cancelled, units_shipped";

	private final JdbcClient jdbc;

	DailySalesRepository(JdbcClient jdbc) {
		this.jdbc = jdbc;
	}

	/** @return {@code false} if this event was processed before (a redelivery) */
	boolean markProcessed(UUID orderId, String status, Instant now) {
		return jdbc.sql("""
				INSERT INTO analytics_processed_event (order_id, status, processed_at)
				VALUES (:orderId, :status, :now)
				ON CONFLICT DO NOTHING
				""")
			.param("orderId", orderId)
			.param("status", status)
			.param("now", Timestamp.from(now))
			.update() == 1;
	}

	/** Adds to the day's counters in one statement, so concurrent updates of one row cannot be lost. */
	void add(String sku, LocalDate day, SalesDelta delta) {
		jdbc.sql("""
				INSERT INTO daily_sales (%s)
				VALUES (:sku, :day, :ordered, :rejected, :cancelled, :shipped)
				ON CONFLICT (sku, day) DO UPDATE SET
				       units_ordered   = daily_sales.units_ordered   + EXCLUDED.units_ordered,
				       units_rejected  = daily_sales.units_rejected  + EXCLUDED.units_rejected,
				       units_cancelled = daily_sales.units_cancelled + EXCLUDED.units_cancelled,
				       units_shipped   = daily_sales.units_shipped   + EXCLUDED.units_shipped
				""".formatted(COLUMNS))
			.param("sku", sku)
			.param("day", day)
			.param("ordered", delta.ordered())
			.param("rejected", delta.rejected())
			.param("cancelled", delta.cancelled())
			.param("shipped", delta.shipped())
			.update();
	}

	/** @return {@code false} if the day already has figures; they are never overwritten */
	boolean insertIfAbsent(DailySales sales) {
		return jdbc.sql("""
				INSERT INTO daily_sales (%s)
				VALUES (:sku, :day, :ordered, :rejected, :cancelled, :shipped)
				ON CONFLICT DO NOTHING
				""".formatted(COLUMNS))
			.param("sku", sales.sku())
			.param("day", sales.day())
			.param("ordered", sales.ordered())
			.param("rejected", sales.rejected())
			.param("cancelled", sales.cancelled())
			.param("shipped", sales.shipped())
			.update() == 1;
	}

	List<DailySales> find(String sku, LocalDate from, LocalDate to) {
		return jdbc.sql("""
				SELECT sku, day, units_ordered AS ordered, units_rejected AS rejected,
				       units_cancelled AS cancelled, units_shipped AS shipped
				  FROM daily_sales
				 WHERE sku = :sku AND day BETWEEN :from AND :to
				 ORDER BY day
				""")
			.param("sku", sku)
			.param("from", from)
			.param("to", to)
			.query(DailySales.class)
			.list();
	}
}
