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

	/**
	 * Bounds no real order exceeds (an order has at most 50 lines of at most 10,000 units each). The
	 * topic is an input like any other: these keep a forged event from writing huge numbers, or text
	 * that later reaches a language model, into the sales figures.
	 */
	static final int MAX_LINES = 50;
	static final int MAX_QUANTITY = 500_000;
	static final int MAX_SKU_LENGTH = 64;
	static final int MAX_STATUS_LENGTH = 32;

	OrderEvent {
		Assert.notNull(orderId, "orderId is required");
		Assert.hasText(to, "to (the new status) is required");
		Assert.isTrue(to.length() <= MAX_STATUS_LENGTH, "to is too long");
		Assert.notNull(lines, "lines are required");
		Assert.isTrue(lines.size() <= MAX_LINES, "more than " + MAX_LINES + " lines");
		Assert.notNull(occurredAt, "occurredAt is required");
	}

	@JsonIgnoreProperties(ignoreUnknown = true)
	record Line(String sku, int quantity) {

		Line {
			Assert.hasText(sku, "sku is required");
			Assert.isTrue(sku.length() <= MAX_SKU_LENGTH && sku.chars().noneMatch(Character::isISOControl),
					"sku must be at most " + MAX_SKU_LENGTH + " printable characters");
			Assert.isTrue(quantity > 0 && quantity <= MAX_QUANTITY, "quantity must be 1.." + MAX_QUANTITY);
		}
	}
}
