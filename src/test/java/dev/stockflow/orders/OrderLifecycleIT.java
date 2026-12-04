package dev.stockflow.orders;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;
import java.util.Map;

import dev.stockflow.IntegrationTest;
import org.junit.jupiter.api.Test;

class OrderLifecycleIT extends IntegrationTest {

	@Test
	void reservePayShipMovesStockOutOfWarehouse() {
		var sku = uniqueSku();
		inventory.registerProduct(sku, "Box", 10);
		var order = place(Map.of(sku, 4));
		assertThat(order.status()).isEqualTo(OrderStatus.RESERVED);

		assertThat(action(order, "pay").status()).isEqualTo(OrderStatus.PAID);
		assertThat(action(order, "ship").status()).isEqualTo(OrderStatus.SHIPPED);

		var level = inventory.level(sku).orElseThrow();
		assertThat(level.available()).isEqualTo(6);
		assertThat(level.reserved()).isZero();
	}

	@Test
	void cancelReturnsStock() {
		var sku = uniqueSku();
		inventory.registerProduct(sku, "Box", 10);
		var order = place(Map.of(sku, 4));

		assertThat(action(order, "cancel").status()).isEqualTo(OrderStatus.CANCELLED);

		var level = inventory.level(sku).orElseThrow();
		assertThat(level.available()).isEqualTo(10);
		assertThat(level.reserved()).isZero();
	}

	@Test
	void illegalTransitionIsConflict() {
		var sku = uniqueSku();
		inventory.registerProduct(sku, "Box", 10);
		var order = place(Map.of(sku, 1));

		var response = http.post().uri("/api/orders/{id}/ship", order.id()).retrieve().toBodilessEntity();

		assertThat(response.getStatusCode().value()).isEqualTo(409);
	}

	@Test
	void multiLineOrderIsAllOrNothing() {
		var plenty = uniqueSku();
		var scarce = uniqueSku();
		inventory.registerProduct(plenty, "Plenty", 100);
		inventory.registerProduct(scarce, "Scarce", 1);

		var order = place(Map.of(plenty, 5, scarce, 2));

		assertThat(order.status()).isEqualTo(OrderStatus.REJECTED);
		assertThat(inventory.level(plenty).orElseThrow().available()).isEqualTo(100);
		assertThat(inventory.level(scarce).orElseThrow().available()).isEqualTo(1);
	}

	@Test
	void unknownSkuIsNotFound() {
		var response = http.post()
			.uri("/api/orders")
			.header("Idempotency-Key", uniqueKey())
			.body(Map.of("lines", List.of(Map.of("sku", "NOPE-" + uniqueKey(), "quantity", 1))))
			.retrieve()
			.toBodilessEntity();
		assertThat(response.getStatusCode().value()).isEqualTo(404);
	}

	private OrderView place(Map<String, Integer> lines) {
		var body = lines.entrySet().stream().map(e -> Map.of("sku", e.getKey(), "quantity", e.getValue())).toList();
		return http.post()
			.uri("/api/orders")
			.header("Idempotency-Key", uniqueKey())
			.body(Map.of("lines", body))
			.retrieve()
			.body(OrderView.class);
	}

	private OrderView action(OrderView order, String action) {
		return http.post().uri("/api/orders/{id}/{action}", order.id(), action).retrieve().body(OrderView.class);
	}
}
