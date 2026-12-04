package dev.stockflow.orders.internal;

import java.net.URI;
import java.util.List;
import java.util.UUID;
import java.util.stream.Collectors;

import dev.stockflow.orders.OrderStatus;
import dev.stockflow.orders.OrderView;
import dev.stockflow.orders.Orders;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotEmpty;
import jakarta.validation.constraints.Positive;
import jakarta.validation.constraints.Size;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/orders")
class OrderController {

	static final String IDEMPOTENCY_KEY = "Idempotency-Key";
	static final String REPLAYED = "Idempotent-Replayed";

	private final Orders orders;

	OrderController(Orders orders) {
		this.orders = orders;
	}

	record LineRequest(@NotBlank String sku, @Positive int quantity) {
	}

	record PlaceOrderRequest(@NotEmpty @Size(max = 50) List<@Valid LineRequest> lines) {
	}

	/**
	 * 201 — reserved, 409 — rejected (not enough stock). A replay with the same key returns the
	 * original order with {@code Idempotent-Replayed: true}.
	 */
	@PostMapping
	ResponseEntity<OrderView> place(@RequestHeader(IDEMPOTENCY_KEY) String key,
			@Valid @RequestBody PlaceOrderRequest body) {
		var lines = body.lines()
			.stream()
			.collect(Collectors.toMap(LineRequest::sku, LineRequest::quantity, Integer::sum));
		var placement = orders.place(key, lines);
		var order = placement.order();
		var status = order.status() == OrderStatus.REJECTED ? HttpStatus.CONFLICT
				: placement.replayed() ? HttpStatus.OK : HttpStatus.CREATED;
		return ResponseEntity.status(status)
			.location(URI.create("/api/orders/" + order.id()))
			.header(REPLAYED, String.valueOf(placement.replayed()))
			.body(order);
	}

	@GetMapping("/{id}")
	OrderView get(@PathVariable UUID id) {
		return orders.get(id);
	}

	@PostMapping("/{id}/pay")
	OrderView pay(@PathVariable UUID id) {
		return orders.pay(id);
	}

	@PostMapping("/{id}/ship")
	OrderView ship(@PathVariable UUID id) {
		return orders.ship(id);
	}

	@PostMapping("/{id}/cancel")
	OrderView cancel(@PathVariable UUID id) {
		return orders.cancel(id);
	}
}
