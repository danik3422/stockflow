package dev.stockflow.security.internal;

import java.time.Duration;
import java.util.List;
import java.util.Set;

import dev.stockflow.security.Roles;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotEmpty;
import jakarta.validation.constraints.Size;
import org.hibernate.validator.constraints.time.DurationMax;
import org.hibernate.validator.constraints.time.DurationMin;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;
import org.springframework.util.Assert;
import org.springframework.validation.annotation.Validated;

/**
 * Settings under {@code stockflow.security}.
 *
 * @param tokenTtl how long an access token is valid
 * @param tokenSecret HMAC key for tokens, at least 32 characters. If unset, a random key is made at
 * startup: fine for one instance, but tokens then die with a restart and are not accepted by other
 * instances, so a deployment with more than one sets it.
 * @param users who may log in. None by default: the demo profile and the tests define their own.
 */
@Validated
@ConfigurationProperties("stockflow.security")
record SecurityProperties(@DefaultValue("15m") @DurationMin(minutes = 1) @DurationMax(hours = 12) Duration tokenTtl,
		@Size(min = 32) String tokenSecret, @DefaultValue List<@Valid User> users) {

	SecurityProperties {
		// TOKEN_SECRET unset resolves to an empty string: same as not configured.
		tokenSecret = tokenSecret == null || tokenSecret.isBlank() ? null : tokenSecret;
	}

	/**
	 * @param password encoded with an id prefix, e.g. {@code {bcrypt}$2a$10$...}
	 */
	record User(@NotBlank @Size(max = 100) String username, @NotBlank String password, @NotEmpty Set<String> roles) {

		User {
			Assert.isTrue(Roles.ALL.containsAll(roles), () -> "Unknown role in " + roles + "; known: " + Roles.ALL);
		}

		@Override
		public String toString() {
			return "User[username=" + username + ", roles=" + roles + "]";
		}
	}
}
