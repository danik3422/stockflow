package dev.stockflow.orders.internal;

import java.time.Duration;

import jakarta.validation.constraints.Positive;
import org.hibernate.validator.constraints.time.DurationMin;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;
import org.springframework.validation.annotation.Validated;

/**
 * Settings under {@code stockflow.orders}.
 *
 * @param paymentTimeout how long a reserved order may stay unpaid before it is cancelled
 * @param expiryCheckInterval how often the expiry job looks for overdue orders
 * @param expiryBatchSize how many overdue orders are loaded per query
 */
@Validated
@ConfigurationProperties("stockflow.orders")
record OrderProperties(
		@DefaultValue("15m") @DurationMin(seconds = 1) Duration paymentTimeout,
		@DefaultValue("30s") @DurationMin(seconds = 1) Duration expiryCheckInterval,
		@DefaultValue("100") @Positive int expiryBatchSize) {
}
