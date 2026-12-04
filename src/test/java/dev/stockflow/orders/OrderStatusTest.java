package dev.stockflow.orders;

import static dev.stockflow.orders.OrderStatus.CANCELLED;
import static dev.stockflow.orders.OrderStatus.NEW;
import static dev.stockflow.orders.OrderStatus.PAID;
import static dev.stockflow.orders.OrderStatus.REJECTED;
import static dev.stockflow.orders.OrderStatus.RESERVED;
import static dev.stockflow.orders.OrderStatus.SHIPPED;
import static org.assertj.core.api.Assertions.assertThat;

import java.util.Arrays;
import java.util.Map;
import java.util.Set;
import java.util.stream.Stream;

import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.MethodSource;

class OrderStatusTest {

	/** The state machine as drawn in the OrderStatus Javadoc. Any new edge must be added here too. */
	private static final Map<OrderStatus, Set<OrderStatus>> SPECIFICATION = Map.of(
			NEW, Set.of(RESERVED, REJECTED),
			RESERVED, Set.of(PAID, CANCELLED),
			PAID, Set.of(SHIPPED, CANCELLED),
			REJECTED, Set.of(),
			SHIPPED, Set.of(),
			CANCELLED, Set.of());

	static Stream<Arguments> allPairs() {
		return Arrays.stream(OrderStatus.values())
			.flatMap(from -> Arrays.stream(OrderStatus.values()).map(to -> Arguments.of(from, to)));
	}

	@ParameterizedTest(name = "{0} -> {1}")
	@MethodSource("allPairs")
	void everyTransitionMatchesSpecification(OrderStatus from, OrderStatus to) {
		assertThat(from.canTransitionTo(to)).isEqualTo(SPECIFICATION.get(from).contains(to));
	}

	@ParameterizedTest
	@CsvSource({ "NEW,false", "RESERVED,true", "PAID,true", "SHIPPED,false", "CANCELLED,false", "REJECTED,false" })
	void onlyReservedAndPaidOrdersHoldStock(OrderStatus status, boolean holdsStock) {
		assertThat(status.holdsStock()).isEqualTo(holdsStock);
	}
}
