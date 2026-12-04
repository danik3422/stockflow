package dev.stockflow.analytics.internal;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.LocalDate;
import java.util.List;

import dev.stockflow.IntegrationTest;
import dev.stockflow.analytics.DailySales;
import dev.stockflow.analytics.Sales;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;

class SalesHistoryGeneratorIT extends IntegrationTest {

	@Autowired
	SalesHistoryGenerator generator;

	@Autowired
	DailySalesRepository repository;

	@Autowired
	AnalyticsProperties properties;

	@Autowired
	Sales sales;

	@Test
	void fillsEveryPastDayButNotToday() {
		var sku = uniqueSku();
		var today = today();

		assertThat(generator.generate(30, List.of(sku))).isEqualTo(30);

		var history = sales.daily(sku, today.minusDays(60), today);
		assertThat(history).hasSize(30);
		assertThat(history.getFirst().day()).isEqualTo(today.minusDays(30));
		assertThat(history.getLast().day()).isEqualTo(today.minusDays(1));
	}

	@Test
	void neverOverwritesRealSalesAndCanRunAgain() {
		var sku = uniqueSku();
		var yesterday = today().minusDays(1);
		repository.add(sku, yesterday, new SalesDelta(7, 0, 0, 0));

		assertThat(generator.generate(10, List.of(sku))).isEqualTo(9);
		assertThat(generator.generate(10, List.of(sku))).isZero();

		assertThat(sales.daily(sku, yesterday, yesterday)).containsExactly(new DailySales(sku, yesterday, 7, 0, 0, 0));
	}

	private LocalDate today() {
		return LocalDate.ofInstant(clock.instant(), properties.zone());
	}
}
