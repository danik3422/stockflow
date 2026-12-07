package dev.stockflow.security.internal;

import java.time.Clock;

import com.fasterxml.jackson.annotation.JsonProperty;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.GrantedAuthority;
import org.springframework.security.oauth2.jose.jws.MacAlgorithm;
import org.springframework.security.oauth2.jwt.JwsHeader;
import org.springframework.security.oauth2.jwt.JwtClaimsSet;
import org.springframework.security.oauth2.jwt.JwtEncoder;
import org.springframework.security.oauth2.jwt.JwtEncoderParameters;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * Exchanges a username and password (HTTP Basic) for a short-lived bearer token. The response
 * follows OAuth 2.0 token responses, so a client written against this can later talk to a real
 * authorization server (Keycloak, Cognito) unchanged.
 */
@RestController
class TokenController {

	static final String ISSUER = "stockflow";
	static final String ROLES_CLAIM = "roles";

	private final JwtEncoder encoder;
	private final SecurityProperties properties;
	private final Clock clock;

	TokenController(JwtEncoder encoder, SecurityProperties properties) {
		this.encoder = encoder;
		this.properties = properties;
		// Wall-clock time on purpose: token expiry is not business time (tests move the business clock).
		this.clock = Clock.systemUTC();
	}

	record TokenResponse(@JsonProperty("access_token") String accessToken,
			@JsonProperty("token_type") String tokenType, @JsonProperty("expires_in") long expiresIn) {
	}

	@PostMapping("/api/auth/token")
	TokenResponse token(Authentication caller) {
		var now = clock.instant();
		var roles = caller.getAuthorities()
			.stream()
			.map(GrantedAuthority::getAuthority)
			.filter(authority -> authority.startsWith("ROLE_"))
			.map(authority -> authority.substring("ROLE_".length()))
			.sorted()
			.toList();
		var claims = JwtClaimsSet.builder()
			.issuer(ISSUER)
			.subject(caller.getName())
			.issuedAt(now)
			.expiresAt(now.plus(properties.tokenTtl()))
			.claim(ROLES_CLAIM, roles)
			.build();
		var header = JwsHeader.with(MacAlgorithm.HS256).type("JWT").build();
		var token = encoder.encode(JwtEncoderParameters.from(header, claims));
		return new TokenResponse(token.getTokenValue(), "Bearer", properties.tokenTtl().toSeconds());
	}
}
