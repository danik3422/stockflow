package dev.stockflow.analytics.internal;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.DayOfWeek;
import java.time.LocalDate;
import java.util.stream.IntStream;

import dev.stockflow.analytics.DailySales;
import org.junit.jupiter.api.Test;

class DemandModelTest {

	private static final LocalDate START = LocalDate.of(2026, 1, 5); // a Monday

	@Test
	void sameProductAndDayAlwaysGiveTheSameFigures() {
		var day = START.plusDays(40);

		assertThat(DemandModel.salesOf("PALLET-EU", day, START)).isEqualTo(DemandModel.salesOf("PALLET-EU", day, START));
	}

	@Test
	void figuresAreConsistent() {
		IntStream.range(0, 365).mapToObj(START::plusDays).map(day -> DemandModel.salesOf("PALLET-EU", day, START))
			.forEach(sales -> {
				assertThat(sales.ordered()).isNotNegative();
				assertThat(sales.rejected()).isNotNegative();
				assertThat(sales.cancelled()).isBetween(0, sales.ordered());
				assertThat(sales.shipped()).isEqualTo(sales.ordered() - sales.cancelled());
			});
	}

	@Test
	void weekdaysSellMoreThanWeekends() {
		var year = IntStream.range(0, 364).mapToObj(START::plusDays).toList();

		double weekday = year.stream().filter(day -> day.getDayOfWeek() == DayOfWeek.MONDAY)
			.mapToInt(day -> DemandModel.salesOf("PALLET-EU", day, START).ordered()).average().orElseThrow();
		double sunday = year.stream().filter(day -> day.getDayOfWeek() == DayOfWeek.SUNDAY)
			.mapToInt(day -> DemandModel.salesOf("PALLET-EU", day, START).ordered()).average().orElseThrow();

		assertThat(weekday).isGreaterThan(sunday);
	}

	@Test
	void productsHaveDifferentDemand() {
		var totals = IntStream.range(0, 5).mapToObj(i -> "SKU-" + i)
			.mapToInt(sku -> IntStream.range(0, 90).mapToObj(START::plusDays)
				.map(day -> DemandModel.salesOf(sku, day, START)).mapToInt(DailySales::ordered).sum())
			.boxed().toList();

		assertThat(totals).doesNotHaveDuplicates();
	}
}
