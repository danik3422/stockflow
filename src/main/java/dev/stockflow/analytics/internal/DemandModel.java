package dev.stockflow.analytics.internal;

import java.time.DayOfWeek;
import java.time.LocalDate;
import java.util.Random;

import dev.stockflow.analytics.DailySales;

/**
 * Plausible, reproducible daily sales for demos and forecast tests: a base level and a yearly
 * trend per product, a weekly pattern, random noise, a few cancellations and the odd stock-out.
 * <p>
 * Every product and day gets its own seeded random generator, so the same SKU and day always
 * produce the same figures, whatever order they are generated in.
 */
final class DemandModel {

	/** Monday to Sunday: busiest early in the week, quiet at the weekend. */
	private static final double[] WEEKDAY_FACTOR = { 1.25, 1.15, 1.05, 1.0, 0.95, 0.7, 0.5 };

	private static final double CANCELLATION_RATE = 0.05;
	private static final double STOCK_OUT_CHANCE = 0.04;

	private DemandModel() {
	}

	/**
	 * @param day the day to generate
	 * @param start first day of the generated history; the trend is measured from here
	 */
	static DailySales salesOf(String sku, LocalDate day, LocalDate start) {
		int profile = Math.floorMod(sku.hashCode(), 1_000_003);
		double base = 3 + profile % 15; // 3..17 units on an average day
		double growthPerYear = (profile / 15 % 7 - 2) / 10.0; // -20% .. +40% a year
		double years = (day.toEpochDay() - start.toEpochDay()) / 365.0;
		double expected = base * weekdayFactor(day.getDayOfWeek()) * (1 + growthPerYear * years);

		var random = new Random(31L * profile + day.toEpochDay());
		int ordered = poisson(random, expected);
		int cancelled = binomial(random, ordered, CANCELLATION_RATE);
		int rejected = random.nextDouble() < STOCK_OUT_CHANCE ? poisson(random, expected / 2) : 0;
		return new DailySales(sku, day, ordered, rejected, cancelled, ordered - cancelled);
	}

	private static double weekdayFactor(DayOfWeek dayOfWeek) {
		return WEEKDAY_FACTOR[dayOfWeek.getValue() - 1];
	}

	/** Knuth's method; fine for the small means used here. */
	private static int poisson(Random random, double mean) {
		double limit = Math.exp(-mean);
		double product = random.nextDouble();
		int count = 0;
		while (product > limit) {
			product *= random.nextDouble();
			count++;
		}
		return count;
	}

	private static int binomial(Random random, int trials, double probability) {
		int successes = 0;
		for (int i = 0; i < trials; i++) {
			if (random.nextDouble() < probability) {
				successes++;
			}
		}
		return successes;
	}
}
