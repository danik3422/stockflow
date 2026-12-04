package dev.stockflow.orders;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

class OrderStatusTest {

	@ParameterizedTest(name = "{0} -> {1} allowed={2}")
	@CsvSource({
			"NEW,RESERVED,true", "NEW,REJECTED,true", "NEW,PAID,false",
			"RESERVED,PAID,true", "RESERVED,CANCELLED,true", "RESERVED,SHIPPED,false",
			"PAID,SHIPPED,true", "PAID,CANCELLED,true", "PAID,RESERVED,false",
			"SHIPPED,CANCELLED,false", "REJECTED,RESERVED,false", "CANCELLED,PAID,false" })
	void transitions(OrderStatus from, OrderStatus to, boolean allowed) {
		assertThat(from.canTransitionTo(to)).isEqualTo(allowed);
	}

	@ParameterizedTest
	@CsvSource({ "REJECTED", "SHIPPED", "CANCELLED" })
	void terminalStatesHaveNoExits(OrderStatus terminal) {
		assertThat(terminal.next()).isEmpty();
	}

	@ParameterizedTest
	@CsvSource({ "NEW,false", "RESERVED,true", "PAID,true", "SHIPPED,false", "CANCELLED,false", "REJECTED,false" })
	void onlyReservedAndPaidHoldStock(OrderStatus status, boolean holds) {
		assertThat(status.holdsStock()).isEqualTo(holds);
	}

}
