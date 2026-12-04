package dev.stockflow.analytics.internal;

import java.time.Instant;
import java.util.List;
import java.util.UUID;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import org.springframework.util.Assert;

/**
 * This module's view of an order event on the {@code stockflow.orders} topic. A separate type from
 * the orders module's event on purpose: the JSON on the topic is the contract, and fields this
 * module does not need are ignored, so the orders module can add fields freely.
 */
@JsonIgnoreProperties(ignoreUnknown = true)
record OrderEvent(UUID orderId, String to, List<Line> lines, Instant occurredAt) {

	OrderEvent {
		Assert.notNull(orderId, "orderId is required");
		Assert.hasText(to, "to (the new status) is required");
		Assert.notNull(lines, "lines are required");
		Assert.notNull(occurredAt, "occurredAt is required");
	}

	@JsonIgnoreProperties(ignoreUnknown = true)
	record Line(String sku, int quantity) {

		Line {
			Assert.hasText(sku, "sku is required");
			Assert.isTrue(quantity > 0, "quantity must be positive");
		}
	}
}
