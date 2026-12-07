package dev.stockflow.orders.internal;

import java.net.URI;
import java.util.List;
import java.util.UUID;
import java.util.stream.Collectors;

import dev.stockflow.inventory.Inventory;
import dev.stockflow.orders.OrderStatus;
import dev.stockflow.orders.OrderView;
import dev.stockflow.orders.Orders;
import dev.stockflow.security.Roles;
import jakarta.validation.Valid;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotEmpty;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Positive;
import jakarta.validation.constraints.Size;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.Authentication;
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

	/** Caps a line so that summing duplicate SKUs (at most 50 lines) can never overflow an int. */
	static final int MAX_QUANTITY_PER_LINE = 10_000;

	private final Orders orders;

	OrderController(Orders orders) {
		this.orders = orders;
	}

	record LineRequest(
			@NotBlank @Size(max = OrderLine.MAX_SKU_LENGTH) @Pattern(regexp = Inventory.SKU_PATTERN) String sku,
			@Positive @Max(MAX_QUANTITY_PER_LINE) int quantity) {
	}

	record PlaceOrderRequest(@NotEmpty @Size(max = 50) List<@Valid @NotNull LineRequest> lines) {
	}

	/**
	 * 201 — reserved, 409 — rejected (not enough stock). A replay with the same key returns the
	 * original order with {@code Idempotent-Replayed: true}. Lines with the same SKU are merged.
	 */
	@PostMapping
	ResponseEntity<OrderView> place(@RequestHeader(IDEMPOTENCY_KEY) @Size(max = Orders.MAX_IDEMPOTENCY_KEY_LENGTH) String key,
			@Valid @RequestBody PlaceOrderRequest body, Authentication caller) {
		var lines = body.lines()
			.stream()
			.collect(Collectors.toMap(LineRequest::sku, LineRequest::quantity, Integer::sum));
		var placement = orders.place(caller.getName(), key, lines);
		var order = placement.order();
		var status = order.status() == OrderStatus.REJECTED ? HttpStatus.CONFLICT
				: placement.replayed() ? HttpStatus.OK : HttpStatus.CREATED;
		return ResponseEntity.status(status)
			.location(URI.create("/api/orders/" + order.id()))
			.header(REPLAYED, String.valueOf(placement.replayed()))
			.body(order);
	}

	/** Staff see any order; a customer sees only their own (anything else is 404). */
	@GetMapping("/{id}")
	OrderView get(@PathVariable UUID id, Authentication caller) {
		return Roles.has(caller, Roles.STAFF) ? orders.get(id) : orders.getOwn(id, caller.getName());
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
	OrderView cancel(@PathVariable UUID id, Authentication caller) {
		return Roles.has(caller, Roles.STAFF) ? orders.cancel(id) : orders.cancelOwn(id, caller.getName());
	}
}
