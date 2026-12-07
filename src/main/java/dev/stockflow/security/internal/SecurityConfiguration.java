package dev.stockflow.security.internal;

import static dev.stockflow.security.Roles.CUSTOMER;
import static dev.stockflow.security.Roles.MANAGER;
import static dev.stockflow.security.Roles.PAYMENTS;
import static dev.stockflow.security.Roles.STAFF;
import static org.springframework.http.HttpMethod.GET;
import static org.springframework.http.HttpMethod.POST;

import java.nio.charset.StandardCharsets;
import java.security.SecureRandom;

import javax.crypto.SecretKey;
import javax.crypto.spec.SecretKeySpec;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.annotation.Order;
import org.springframework.security.config.Customizer;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.config.http.SessionCreationPolicy;
import org.springframework.security.core.userdetails.User;
import org.springframework.security.core.userdetails.UserDetailsService;
import org.springframework.security.crypto.factory.PasswordEncoderFactories;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.security.oauth2.core.DelegatingOAuth2TokenValidator;
import org.springframework.security.oauth2.jose.jws.MacAlgorithm;
import org.springframework.security.oauth2.jwt.JwtDecoder;
import org.springframework.security.oauth2.jwt.JwtEncoder;
import org.springframework.security.oauth2.jwt.JwtValidators;
import org.springframework.security.oauth2.jwt.NimbusJwtDecoder;
import org.springframework.security.oauth2.jwt.NimbusJwtEncoder;
import org.springframework.security.oauth2.server.resource.authentication.JwtAuthenticationConverter;
import org.springframework.security.oauth2.server.resource.authentication.JwtGrantedAuthoritiesConverter;
import org.springframework.security.provisioning.InMemoryUserDetailsManager;
import org.springframework.security.web.SecurityFilterChain;

/**
 * Who may call what. Every endpoint is listed here; anything not listed is refused (fail closed),
 * so a new controller is unreachable until someone decides who may use it.
 * <p>
 * The API is stateless: no session, no cookies, the token travels in a header a browser never
 * adds on its own. That is why CSRF protection is off.
 */
@Configuration(proxyBeanMethods = false)
class SecurityConfiguration {

	private static final Logger log = LoggerFactory.getLogger(SecurityConfiguration.class);

	/** Username and password, only to get a token. */
	@Bean
	@Order(1)
	SecurityFilterChain tokenEndpoint(HttpSecurity http) throws Exception {
		return stateless(http).securityMatcher("/api/auth/token")
			.authorizeHttpRequests(requests -> requests.requestMatchers(POST, "/api/auth/token").authenticated()
				.anyRequest()
				.denyAll())
			.httpBasic(Customizer.withDefaults())
			.build();
	}

	/** Everything else: bearer token, then the role rules. */
	@Bean
	@Order(2)
	SecurityFilterChain api(HttpSecurity http) throws Exception {
		return stateless(http).authorizeHttpRequests(requests -> requests
			// public
			.requestMatchers(GET, "/", "/error", "/actuator/health", "/actuator/health/**").permitAll()
			.requestMatchers(GET, "/v3/api-docs", "/v3/api-docs/**", "/swagger-ui.html", "/swagger-ui/**").permitAll()
			// orders: placing, reading and cancelling check ownership for customers (OrderController)
			.requestMatchers(POST, "/api/orders").hasRole(CUSTOMER)
			.requestMatchers(GET, "/api/orders/*").hasAnyRole(CUSTOMER, STAFF)
			.requestMatchers(POST, "/api/orders/*/cancel").hasAnyRole(CUSTOMER, STAFF)
			.requestMatchers(POST, "/api/orders/*/pay").hasRole(PAYMENTS)
			.requestMatchers(POST, "/api/orders/*/ship").hasRole(STAFF)
			// inventory: the catalogue is for everyone signed in; movements carry order ids
			.requestMatchers(GET, "/api/inventory/low-stock", "/api/inventory/*/movements").hasRole(STAFF)
			.requestMatchers(GET, "/api/inventory", "/api/inventory/*").authenticated()
			.requestMatchers("/api/inventory", "/api/inventory/**").hasRole(STAFF)
			// management
			.requestMatchers("/api/analytics/**", "/api/ai/**").hasRole(MANAGER)
			.requestMatchers("/actuator/**").hasRole(MANAGER)
			.anyRequest()
			.denyAll())
			.oauth2ResourceServer(server -> server.jwt(jwt -> jwt.jwtAuthenticationConverter(rolesFromToken())))
			.build();
	}

	private static HttpSecurity stateless(HttpSecurity http) throws Exception {
		return http.csrf(csrf -> csrf.disable())
			.sessionManagement(session -> session.sessionCreationPolicy(SessionCreationPolicy.STATELESS));
	}

	private static JwtAuthenticationConverter rolesFromToken() {
		var authorities = new JwtGrantedAuthoritiesConverter();
		authorities.setAuthoritiesClaimName(TokenController.ROLES_CLAIM);
		authorities.setAuthorityPrefix("ROLE_");
		var converter = new JwtAuthenticationConverter();
		converter.setJwtGrantedAuthoritiesConverter(authorities);
		return converter;
	}

	@Bean
	SecretKey tokenKey(SecurityProperties properties) {
		if (properties.tokenSecret() != null) {
			return new SecretKeySpec(properties.tokenSecret().getBytes(StandardCharsets.UTF_8), "HmacSHA256");
		}
		log.info("stockflow.security.token-secret is not set: using a random key, tokens end with this instance");
		var key = new byte[32];
		new SecureRandom().nextBytes(key);
		return new SecretKeySpec(key, "HmacSHA256");
	}

	@Bean
	JwtEncoder jwtEncoder(SecretKey tokenKey) {
		return NimbusJwtEncoder.withSecretKey(tokenKey).build();
	}

	@Bean
	JwtDecoder jwtDecoder(SecretKey tokenKey) {
		var decoder = NimbusJwtDecoder.withSecretKey(tokenKey).macAlgorithm(MacAlgorithm.HS256).build();
		decoder.setJwtValidator(new DelegatingOAuth2TokenValidator<>(JwtValidators.createDefaultWithIssuer(TokenController.ISSUER)));
		return decoder;
	}

	@Bean
	PasswordEncoder passwordEncoder() {
		return PasswordEncoderFactories.createDelegatingPasswordEncoder();
	}

	@Bean
	UserDetailsService users(SecurityProperties properties) {
		var users = properties.users()
			.stream()
			.map(user -> User.withUsername(user.username())
				.password(user.password())
				.roles(user.roles().toArray(String[]::new))
				.build())
			.toList();
		return new InMemoryUserDetailsManager(users);
	}
}
