package dev.stockflow.inventory;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.tuple;

import java.util.List;
import java.util.Map;

import dev.stockflow.IntegrationTest;
import org.junit.jupiter.api.Test;
import org.springframework.core.ParameterizedTypeReference;
import org.springframework.http.HttpStatus;

class StockJournalIT extends IntegrationTest {

	@Test
	void everyStockChangeIsJournaledWithItsOrder() {
		var sku = givenProduct(10);
		inventory.restock(sku, 5);
		var order = placeReservedOrder(sku, 4);
		transition(order.id(), "pay");
		transition(order.id(), "ship");

		assertThat(inventory.movements(sku, 0, 100))
			.extracting(StockMovement::type, StockMovement::quantity, StockMovement::orderId)
			.containsExactly(
					tuple(MovementType.RECEIVED, 10, null),
					tuple(MovementType.RECEIVED, 5, null),
					tuple(MovementType.RESERVED, 4, order.id()),
					tuple(MovementType.SHIPPED, 4, order.id()));
	}

	@Test
	void rejectedOrderLeavesNoTraceInJournal() {
		var plenty = givenProduct(100);
		var scarce = givenProduct(1);

		var response = placeOrder(uniqueKey(), Map.of(plenty, 1, scarce, 5));

		assertThat(response.getStatusCode()).isEqualTo(HttpStatus.CONFLICT);
		assertThat(inventory.movements(plenty, 0, 100)).extracting(StockMovement::type)
			.containsExactly(MovementType.RECEIVED);
		assertThat(inventory.movements(scarce, 0, 100)).extracting(StockMovement::type)
			.containsExactly(MovementType.RECEIVED);
	}

	@Test
	void journalIsPagedByIdOverHttp() {
		var sku = givenProduct(1);
		inventory.restock(sku, 2);
		inventory.restock(sku, 3);

		var firstPage = journalPage(sku, 0, 2);
		var secondPage = journalPage(sku, firstPage.getLast().id(), 2);

		assertThat(firstPage).extracting(StockMovement::quantity).containsExactly(1, 2);
		assertThat(secondPage).extracting(StockMovement::quantity).containsExactly(3);
		assertThat(secondPage.getFirst().occurredAt()).isNotNull();
	}

	private List<StockMovement> journalPage(String sku, long after, int limit) {
		return asStaff.get()
			.uri("/api/inventory/{sku}/movements?after={after}&limit={limit}", sku, after, limit)
			.retrieve()
			.body(new ParameterizedTypeReference<>() {
			});
	}
}
