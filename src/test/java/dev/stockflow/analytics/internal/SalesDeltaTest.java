package dev.stockflow.analytics.internal;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

class SalesDeltaTest {

	@Test
	void eachCountedStatusFillsItsOwnColumn() {
		assertThat(SalesDelta.of("RESERVED", 4)).contains(new SalesDelta(4, 0, 0, 0));
		assertThat(SalesDelta.of("REJECTED", 4)).contains(new SalesDelta(0, 4, 0, 0));
		assertThat(SalesDelta.of("CANCELLED", 4)).contains(new SalesDelta(0, 0, 4, 0));
		assertThat(SalesDelta.of("SHIPPED", 4)).contains(new SalesDelta(0, 0, 0, 4));
	}

	@ParameterizedTest
	@ValueSource(strings = { "NEW", "PAID", "SOMETHING_NEW" })
	void otherStatusesDoNotChangeSales(String status) {
		assertThat(SalesDelta.counts(status)).isFalse();
	}
}
