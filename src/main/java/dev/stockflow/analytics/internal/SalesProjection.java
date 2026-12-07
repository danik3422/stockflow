package dev.stockflow.analytics.internal;

import java.time.Clock;
import java.time.Duration;
import java.time.LocalDate;
import java.util.Comparator;
import java.util.List;

import dev.stockflow.analytics.DailySales;
import dev.stockflow.analytics.Sales;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.util.Assert;

/**
 * Turns order events into daily sales. Applying an event is idempotent: the dedup row and the
 * counters commit together, so an event redelivered by Kafka is counted exactly once.
 */
@Service
class SalesProjection implements Sales {

	private final DailySalesRepository repository;
	private final AnalyticsProperties properties;
	/** Clocks of the app instances may differ a little. */
	private static final Duration CLOCK_SKEW = Duration.ofMinutes(5);

	/** Far beyond Kafka's retention: only a forged or broken event is this old. */
	private static final Duration MAX_AGE = Duration.ofDays(366);

	private final Clock clock;

	SalesProjection(DailySalesRepository repository, AnalyticsProperties properties, Clock clock) {
		this.repository = repository;
		this.properties = properties;
		this.clock = clock;
	}

	/**
	 * Books the event on the shop's local day it happened. Ignored if its status does not count or it
	 * was applied before. Rows are updated in SKU order, so concurrent consumers cannot deadlock.
	 */
	@Transactional
	void apply(OrderEvent event) {
		requirePlausibleTime(event);
		if (!SalesDelta.counts(event.to()) || !repository.markProcessed(event.orderId(), event.to(), clock.instant())) {
			return;
		}
		var day = LocalDate.ofInstant(event.occurredAt(), properties.zone());
		event.lines()
			.stream()
			.sorted(Comparator.comparing(OrderEvent.Line::sku))
			.forEach(line -> SalesDelta.of(event.to(), line.quantity())
				.ifPresent(delta -> repository.add(line.sku(), day, delta)));
	}

	/**
	 * An event from the future, or older than a year, did not come from the orders module: refused
	 * (no retry, straight to the dead-letter topic) instead of rewriting past or future days.
	 */
	private void requirePlausibleTime(OrderEvent event) {
		var now = clock.instant();
		if (event.occurredAt().isAfter(now.plus(CLOCK_SKEW)) || event.occurredAt().isBefore(now.minus(MAX_AGE))) {
			throw new IllegalArgumentException("Order event " + event.orderId() + " has an implausible time");
		}
	}

	@Override
	@Transactional(readOnly = true)
	public List<DailySales> daily(String sku, LocalDate from, LocalDate to) {
		Assert.hasText(sku, "sku is required");
		Assert.isTrue(!from.isAfter(to), "from must not be after to");
		return repository.find(sku, from, to);
	}
}
