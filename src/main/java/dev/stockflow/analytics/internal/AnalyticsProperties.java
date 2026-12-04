package dev.stockflow.analytics.internal;

import java.time.Duration;
import java.time.ZoneId;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.PositiveOrZero;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;
import org.springframework.validation.annotation.Validated;

/**
 * Settings under {@code stockflow.analytics}.
 *
 * @param topic where order events come from
 * @param deadLetterTopic where events that cannot be processed go, so they do not block the rest
 * @param zone time zone that decides which day an event belongs to
 * @param retries how many times a failing event is retried before it goes to the dead-letter topic
 * @param retryInterval pause between retries
 * @param demoHistoryDays days of generated sales history per product at startup; 0 turns it off
 */
@Validated
@ConfigurationProperties("stockflow.analytics")
record AnalyticsProperties(
		@DefaultValue("stockflow.orders") @NotBlank String topic,
		@DefaultValue("stockflow.orders.analytics-dlt") @NotBlank String deadLetterTopic,
		@DefaultValue("Europe/Warsaw") @NotNull ZoneId zone,
		@DefaultValue("3") @PositiveOrZero int retries,
		@DefaultValue("1s") @NotNull Duration retryInterval,
		@DefaultValue("0") @PositiveOrZero int demoHistoryDays) {
}
