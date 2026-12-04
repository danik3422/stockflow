package dev.stockflow.orders.internal;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.util.List;

import dev.stockflow.orders.InvalidOrderException;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

class OrderLineTest {

	@ParameterizedTest
	@ValueSource(ints = { 0, -1 })
	void quantityMustBePositive(int quantity) {
		assertThatThrownBy(() -> new OrderLine("SKU", quantity)).isInstanceOf(InvalidOrderException.class);
	}

	@Test
	void skuMustFitTheColumn() {
		assertThatThrownBy(() -> new OrderLine("X".repeat(OrderLine.MAX_SKU_LENGTH + 1), 1))
			.isInstanceOf(InvalidOrderException.class);
		assertThat(new OrderLine("X".repeat(OrderLine.MAX_SKU_LENGTH), 1).sku()).hasSize(OrderLine.MAX_SKU_LENGTH);
	}

	@Test
	void sameLinesGiveSameFingerprintAndDifferentLinesDoNot() {
		var lines = List.of(new OrderLine("A", 1), new OrderLine("B", 2));

		assertThat(RequestFingerprint.of(lines)).isEqualTo(RequestFingerprint.of(List.copyOf(lines)))
			.isNotEqualTo(RequestFingerprint.of(List.of(new OrderLine("A", 1), new OrderLine("B", 3))))
			.hasSize(64);
	}
}
