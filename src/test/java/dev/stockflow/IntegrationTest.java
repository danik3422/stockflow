package dev.stockflow;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

import dev.stockflow.inventory.Inventory;
import dev.stockflow.orders.OrderView;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.context.annotation.Primary;
import org.springframework.core.ParameterizedTypeReference;
import org.springframework.http.HttpStatus;
import org.springframework.http.HttpStatusCode;
import org.springframework.http.ResponseEntity;
import org.springframework.web.client.RestClient;

/**
 * Base class: the full application on a random port against containerized PostgreSQL and Kafka,
 * with a scripted stand-in for the language model ({@link ScriptedChatModel}).
 * <p>
 * All subclasses share one Spring context, so containers start once per run. Tests isolate their
 * data with unique SKUs and idempotency keys instead of cleaning tables. Because the clock and the
 * database are shared, test classes must not run in parallel.
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
		properties = {
				// Tests run the expiry job themselves; the scheduler would only fire after an hour.
				"stockflow.orders.expiry-check-interval=1h",
				// Short enough to test the AI query timeout without slowing the suite down.
				"stockflow.ai.statement-timeout=1s",
				// One sign-in per role, plus a second customer to test ownership. Password = username.
				"stockflow.security.users[0].username=alice", "stockflow.security.users[0].password={noop}alice",
				"stockflow.security.users[0].roles=CUSTOMER",
				"stockflow.security.users[1].username=bob", "stockflow.security.users[1].password={noop}bob",
				"stockflow.security.users[1].roles=CUSTOMER",
				"stockflow.security.users[2].username=staff", "stockflow.security.users[2].password={noop}staff",
				"stockflow.security.users[2].roles=STAFF",
				"stockflow.security.users[3].username=manager", "stockflow.security.users[3].password={noop}manager",
				"stockflow.security.users[3].roles=MANAGER",
				"stockflow.security.users[4].username=payments", "stockflow.security.users[4].password={noop}payments",
				"stockflow.security.users[4].roles=PAYMENTS" })
@Import({ TestcontainersConfiguration.class, IntegrationTest.TestClockConfiguration.class })
public abstract class IntegrationTest {

	@TestConfiguration(proxyBeanMethods = false)
	static class TestClockConfiguration {

		@Bean
		@Primary
		MutableClock testClock() {
			return new MutableClock();
		}

		@Bean
		@Primary
		ScriptedChatModel scriptedChatModel() {
			return new ScriptedChatModel();
		}
	}

	@LocalServerPort
	private int port;

	@Autowired
	protected Inventory inventory;

	@Autowired
	protected MutableClock clock;

	@Autowired
	protected ScriptedChatModel model;

	/** Tokens per server and user, reused across tests until shortly before they expire. */
	private static final Map<String, Token> TOKENS = new ConcurrentHashMap<>();

	private record Token(String value, Instant expiresAt) {
	}

	/** Signed in as customer alice: the default caller, who places the orders in most tests. */
	protected RestClient http;

	/** Signed in as another customer. */
	protected RestClient asBob;

	protected RestClient asStaff;

	protected RestClient asManager;

	/** The payment provider. */
	protected RestClient asPayments;

	/** No token at all. */
	protected RestClient anonymous;

	@BeforeEach
	void setUpClients() {
		http = client("alice");
		asBob = client("bob");
		asStaff = client("staff");
		asManager = client("manager");
		asPayments = client("payments");
		anonymous = client(null);
	}

	private RestClient client(String user) {
		var builder = baseClient();
		if (user != null) {
			builder.requestInterceptor((request, body, execution) -> {
				request.getHeaders().setBearerAuth(tokenFor(user));
				return execution.execute(request, body);
			});
		}
		return builder.build();
	}

	private RestClient.Builder baseClient() {
		return RestClient.builder()
			.baseUrl("http://localhost:" + port)
			.defaultStatusHandler(HttpStatusCode::isError, (request, response) -> {
				// Let tests assert on 4xx/5xx instead of throwing.
			});
	}

	/** Signs in through the real token endpoint, as a client would. */
	protected String tokenFor(String user) {
		var cached = TOKENS.get(port + "/" + user);
		if (cached != null && cached.expiresAt().isAfter(Instant.now().plusSeconds(60))) {
			return cached.value();
		}
		var response = baseClient().build()
			.post()
			.uri("/api/auth/token")
			.headers(headers -> headers.setBasicAuth(user, user))
			.retrieve()
			.toEntity(new ParameterizedTypeReference<Map<String, Object>>() {
			});
		assertThat(response.getStatusCode()).as("sign-in of " + user).isEqualTo(HttpStatus.OK);
		var body = response.getBody();
		var token = new Token((String) body.get("access_token"),
				Instant.now().plusSeconds(((Number) body.get("expires_in")).longValue()));
		TOKENS.put(port + "/" + user, token);
		return token.value();
	}

	@AfterEach
	void resetClockAndModel() {
		clock.reset();
		model.verifyAndReset();
	}

	// --- Test data ---

	protected static String uniqueSku() {
		return "SKU-" + UUID.randomUUID().toString().substring(0, 8);
	}

	protected static String uniqueKey() {
		return UUID.randomUUID().toString();
	}

	/** Registers a product with a fresh SKU and returns the SKU. */
	protected String givenProduct(int quantity) {
		return givenProduct(quantity, 0);
	}

	protected String givenProduct(int quantity, int reorderPoint) {
		var sku = uniqueSku();
		inventory.registerProduct(sku, "Test product " + sku, quantity, reorderPoint);
		return sku;
	}

	// --- Orders API ---

	protected ResponseEntity<OrderView> placeOrder(String idempotencyKey, Map<String, Integer> quantitiesBySku) {
		var lines = quantitiesBySku.entrySet()
			.stream()
			.map(line -> Map.of("sku", line.getKey(), "quantity", line.getValue()))
			.toList();
		return http.post()
			.uri("/api/orders")
			.header("Idempotency-Key", idempotencyKey)
			.body(Map.of("lines", lines))
			.retrieve()
			.toEntity(OrderView.class);
	}

	/** Places a one-line order and checks that stock was reserved. */
	protected OrderView placeReservedOrder(String sku, int quantity) {
		var response = placeOrder(uniqueKey(), Map.of(sku, quantity));
		assertThat(response.getStatusCode()).isEqualTo(HttpStatus.CREATED);
		return response.getBody();
	}

	/**
	 * Calls {@code POST /api/orders/{id}/{action}} as whoever does that in real life: pay as the
	 * payment provider, ship as staff, cancel as the customer (alice). Returns only the status.
	 */
	protected HttpStatusCode tryTransition(UUID orderId, String action) {
		return callerFor(action).post()
			.uri("/api/orders/{id}/{action}", orderId, action)
			.retrieve()
			.toBodilessEntity()
			.getStatusCode();
	}

	/** Like {@link #tryTransition} but expects success and returns the updated order. */
	protected OrderView transition(UUID orderId, String action) {
		var response = callerFor(action).post()
			.uri("/api/orders/{id}/{action}", orderId, action)
			.retrieve()
			.toEntity(OrderView.class);
		assertThat(response.getStatusCode()).isEqualTo(HttpStatus.OK);
		return response.getBody();
	}

	private RestClient callerFor(String action) {
		return switch (action) {
			case "pay" -> asPayments;
			case "ship" -> asStaff;
			default -> http;
		};
	}

	protected static List<Integer> statusCodes(List<HttpStatusCode> statuses) {
		return statuses.stream().map(HttpStatusCode::value).toList();
	}
}
