package dev.stockflow.inventory;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;
import java.util.Map;

import dev.stockflow.IntegrationTest;
import org.junit.jupiter.api.Test;
import org.springframework.core.ParameterizedTypeReference;

class ReorderPointIT extends IntegrationTest {

	@Test
	void productBecomesLowStockWhenAvailableDropsToReorderPoint() {
		var sku = givenProduct(10, 3);
		assertThat(lowStockSkus()).doesNotContain(sku);

		placeReservedOrder(sku, 7);

		assertThat(lowStockSkus()).contains(sku);
	}

	@Test
	void productWithoutReorderPointIsNeverLowStock() {
		var sku = givenProduct(0);

		assertThat(lowStockSkus()).doesNotContain(sku);
	}

	@Test
	void raisingReorderPointAboveAvailableMakesProductLowStock() {
		var sku = givenProduct(10);

		var updated = asStaff.put()
			.uri("/api/inventory/{sku}/reorder-point", sku)
			.body(Map.of("reorderPoint", 12))
			.retrieve()
			.body(StockLevel.class);

		assertThat(updated.reorderPoint()).isEqualTo(12);
		assertThat(lowStockSkus()).contains(sku);
	}

	private List<String> lowStockSkus() {
		List<StockLevel> levels = asStaff.get()
			.uri("/api/inventory/low-stock")
			.retrieve()
			.body(new ParameterizedTypeReference<>() {
			});
		return levels.stream().map(StockLevel::sku).toList();
	}
}
