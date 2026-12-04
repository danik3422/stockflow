package dev.stockflow.analytics.internal;

import java.time.Clock;
import java.time.LocalDate;
import java.util.List;

import dev.stockflow.inventory.Inventory;
import dev.stockflow.inventory.StockLevel;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.stereotype.Component;

/**
 * Fills past days with generated sales for every product, so dashboards and forecasts have
 * history to work with on a fresh database. Off by default; the {@code demo} profile turns it on.
 * <p>
 * Only days before today are generated, and days that already have figures are left alone, so
 * running it again changes nothing and it needs no transaction: a run that stops halfway is
 * completed by the next one.
 * <p>
 * Demo only: generated and real figures are not told apart. A real event for a past day (a late
 * or replayed event) adds to generated figures, and a day with any real sale is not generated.
 */
@Component
class SalesHistoryGenerator implements ApplicationRunner {

	private static final Logger log = LoggerFactory.getLogger(SalesHistoryGenerator.class);

	private final Inventory inventory;
	private final DailySalesRepository repository;
	private final AnalyticsProperties properties;
	private final Clock clock;

	SalesHistoryGenerator(Inventory inventory, DailySalesRepository repository, AnalyticsProperties properties,
			Clock clock) {
		this.inventory = inventory;
		this.repository = repository;
		this.properties = properties;
		this.clock = clock;
	}

	@Override
	public void run(ApplicationArguments args) {
		if (properties.demoHistoryDays() > 0) {
			int days = generate(properties.demoHistoryDays());
			log.info("Generated demo sales history: {} product-day(s)", days);
		}
	}

	/** Generates history for every product. @return number of product-days written */
	int generate(int days) {
		return generate(days, inventory.levels().stream().map(StockLevel::sku).toList());
	}

	/** @return number of product-days written */
	int generate(int days, List<String> skus) {
		var today = LocalDate.ofInstant(clock.instant(), properties.zone());
		var start = today.minusDays(days);
		int written = 0;
		for (var sku : skus) {
			for (var day = start; day.isBefore(today); day = day.plusDays(1)) {
				if (repository.insertIfAbsent(DemandModel.salesOf(sku, day, start))) {
					written++;
				}
			}
		}
		return written;
	}
}
