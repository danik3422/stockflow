package dev.stockflow.ai.internal;

import java.time.Duration;
import java.time.ZoneId;
import java.time.ZoneOffset;

import jakarta.validation.Valid;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Positive;
import jakarta.validation.constraints.PositiveOrZero;
import org.hibernate.validator.constraints.time.DurationMax;
import org.hibernate.validator.constraints.time.DurationMin;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;
import org.springframework.util.Assert;
import org.springframework.validation.annotation.Validated;

/**
 * Settings under {@code stockflow.ai}.
 *
 * @param schema database schema holding the views questions may read
 * @param reader the login generated SQL runs as; it may read only {@code schema}
 * @param statementTimeout longest a generated query may run
 * @param maxRows most rows returned to the client
 * @param summaryRows most rows shown to the model when it writes the answer in words
 * @param repairAttempts how often the model may fix SQL that was rejected or failed
 * @param maxConcurrentRequests model calls in flight at once; more wait briefly, then get 503
 * @param zone the shop's time zone (a region such as Europe/Warsaw): dates in questions and results
 * are local to it
 */
@Validated
@ConfigurationProperties("stockflow.ai")
record AiProperties(
		// Both are put into SQL as identifiers (they cannot be bind parameters), hence the strict pattern.
		@DefaultValue("ai") @Pattern(regexp = IDENTIFIER) String schema,
		@Valid @NotNull Reader reader,
		@DefaultValue("5s") @DurationMin(millis = 100) @DurationMax(minutes = 1) Duration statementTimeout,
		@DefaultValue("200") @Positive @Max(10_000) int maxRows,
		@DefaultValue("20") @Positive int summaryRows,
		@DefaultValue("1") @PositiveOrZero @Max(3) int repairAttempts,
		@DefaultValue("2") @Positive int maxConcurrentRequests,
		@DefaultValue("Europe/Warsaw") @NotNull ZoneId zone) {

	static final String IDENTIFIER = "[a-z_][a-z0-9_]{0,62}";

	/**
	 * A separate database login with its own connection pool, created by migration V9.
	 *
	 * @param poolSize connections for generated SQL, apart from the application's pool
	 */
	record Reader(@DefaultValue("stockflow_ai_reader") @Pattern(regexp = IDENTIFIER) String username,
			@NotBlank String password, @DefaultValue("2") @Positive @Max(20) int poolSize) {

		@Override
		public String toString() {
			return "Reader[username=" + username + ", poolSize=" + poolSize + "]";
		}
	}

	AiProperties {
		// Goes into SET TIME ZONE, which reads offsets like "+02:00" POSIX-style (sign flipped).
		Assert.isTrue(!(zone instanceof ZoneOffset), "stockflow.ai.zone must be a region such as Europe/Warsaw");
	}
}
