package dev.stockflow.security;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.Base64;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import dev.stockflow.IntegrationTest;
import dev.stockflow.orders.OrderView;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.client.RestClient;

/**
 * Who may call what, over real HTTP with real tokens. The attacks from the security audit: paying,
 * shipping or cancelling someone else's order, inventing stock, reading another customer's order.
 */
class AccessControlIT extends IntegrationTest {

	@Test
	void withoutATokenOnlyHealthAndDocsAreOpen() {
		assertThat(status(anonymous, HttpMethod.GET, "/api/inventory")).isEqualTo(401);
		assertThat(status(anonymous, HttpMethod.GET, "/api/orders/" + UUID.randomUUID())).isEqualTo(401);
		assertThat(status(anonymous, HttpMethod.POST, "/api/ai/questions")).isEqualTo(401);
		assertThat(status(anonymous, HttpMethod.GET, "/actuator/metrics")).isEqualTo(401);

		assertThat(status(anonymous, HttpMethod.GET, "/actuator/health")).isEqualTo(200);
		assertThat(status(anonymous, HttpMethod.GET, "/v3/api-docs")).isEqualTo(200);
	}

	@Test
	void signInNeedsTheRightPassword() {
		var response = anonymous.post()
			.uri("/api/auth/token")
			.headers(headers -> headers.setBasicAuth("alice", "wrong"))
			.retrieve()
			.toBodilessEntity();

		assertThat(response.getStatusCode()).isEqualTo(HttpStatus.UNAUTHORIZED);
	}

	@Test
	void forgedOrAlteredTokensAreRefused() {
		var token = tokenFor("alice");
		var parts = token.split("\\.");
		// Same signature, payload claiming the PAYMENTS role.
		var payload = Base64.getUrlEncoder()
			.withoutPadding()
			.encodeToString("{\"iss\":\"stockflow\",\"sub\":\"alice\",\"roles\":[\"PAYMENTS\"],\"exp\":4102444800}".getBytes());
		var altered = parts[0] + "." + payload + "." + parts[2];
		// Unsigned token ("alg":"none").
		var unsigned = Base64.getUrlEncoder().withoutPadding().encodeToString("{\"alg\":\"none\"}".getBytes())
				+ "." + payload + ".";

		for (var forged : new String[] { altered, unsigned, "not-a-token" }) {
			var response = anonymous.post()
				.uri("/api/orders/{id}/pay", UUID.randomUUID())
				.headers(headers -> headers.setBearerAuth(forged))
				.retrieve()
				.toBodilessEntity();
			assertThat(response.getStatusCode()).as(forged).isEqualTo(HttpStatus.UNAUTHORIZED);
		}
	}

	@Test
	void onlyThePaymentProviderMarksOrdersPaid() {
		var order = placeReservedOrder(givenProduct(5), 1);

		for (var caller : new RestClient[] { http, asStaff, asManager }) {
			assertThat(status(caller, HttpMethod.POST, "/api/orders/" + order.id() + "/pay")).isEqualTo(403);
		}
		assertThat(status(asPayments, HttpMethod.POST, "/api/orders/" + order.id() + "/pay")).isEqualTo(200);
	}

	@Test
	void onlyStaffShipAndChangeStock() {
		var sku = givenProduct(5);
		var order = placeReservedOrder(sku, 1);
		transition(order.id(), "pay");

		assertThat(status(http, HttpMethod.POST, "/api/orders/" + order.id() + "/ship")).isEqualTo(403);
		assertThat(status(asPayments, HttpMethod.POST, "/api/orders/" + order.id() + "/ship")).isEqualTo(403);
		assertThat(statusWithBody(http, HttpMethod.POST, "/api/inventory/" + sku + "/restock", Map.of("quantity", 1_000)))
			.isEqualTo(403);
		assertThat(statusWithBody(http, HttpMethod.POST, "/api/inventory",
				Map.of("sku", uniqueSku(), "name", "Planted", "quantity", 1, "reorderPoint", 0)))
			.isEqualTo(403);
		assertThat(status(http, HttpMethod.GET, "/api/inventory/" + sku + "/movements")).isEqualTo(403);
		assertThat(status(http, HttpMethod.GET, "/api/inventory/low-stock")).isEqualTo(403);

		assertThat(status(asStaff, HttpMethod.POST, "/api/orders/" + order.id() + "/ship")).isEqualTo(200);
	}

	@Test
	void customersSeeTheCatalogueButNotTheBusinessNumbers() {
		var sku = givenProduct(5);

		assertThat(status(http, HttpMethod.GET, "/api/inventory")).isEqualTo(200);
		assertThat(status(http, HttpMethod.GET, "/api/inventory/" + sku)).isEqualTo(200);
		assertThat(status(http, HttpMethod.GET, "/api/analytics/daily-sales?sku=" + sku + "&from=2026-01-01&to=2026-01-31"))
			.isEqualTo(403);
		assertThat(statusWithBody(http, HttpMethod.POST, "/api/ai/questions", Map.of("question", "orders?"))).isEqualTo(403);
		assertThat(status(asStaff, HttpMethod.GET, "/actuator/metrics")).isEqualTo(403);
		assertThat(status(asManager, HttpMethod.GET, "/actuator/metrics")).isEqualTo(200);
	}

	@Test
	void customersOnlySeeAndCancelTheirOwnOrders() {
		var order = placeReservedOrder(givenProduct(5), 1);

		// To bob, alice's order does not exist: same answer as a random id.
		assertThat(status(asBob, HttpMethod.GET, "/api/orders/" + order.id())).isEqualTo(404);
		assertThat(status(asBob, HttpMethod.POST, "/api/orders/" + order.id() + "/cancel")).isEqualTo(404);

		var seenByAlice = http.get().uri("/api/orders/{id}", order.id()).retrieve().body(OrderView.class);
		assertThat(seenByAlice.customer()).isEqualTo("alice");
		assertThat(status(asStaff, HttpMethod.GET, "/api/orders/" + order.id())).isEqualTo(200);
		assertThat(status(asStaff, HttpMethod.POST, "/api/orders/" + order.id() + "/cancel")).isEqualTo(200);
	}

	@Test
	void idempotencyKeysBelongToOneCustomer() {
		var sku = givenProduct(5);
		var key = uniqueKey();
		var body = Map.of("lines", List.of(Map.of("sku", sku, "quantity", 1)));

		var alices = asCustomer(http, key, body);
		var bobs = asCustomer(asBob, key, body);

		assertThat(alices.getStatusCode()).isEqualTo(HttpStatus.CREATED);
		assertThat(bobs.getStatusCode()).isEqualTo(HttpStatus.CREATED);
		assertThat(bobs.getBody().id()).isNotEqualTo(alices.getBody().id());
		assertThat(bobs.getBody().customer()).isEqualTo("bob");
	}

	@Test
	void staffAndProviderCannotPlaceOrders() {
		var body = Map.of("lines", List.of(Map.of("sku", givenProduct(5), "quantity", 1)));

		assertThat(asCustomer(asStaff, uniqueKey(), body).getStatusCode().value()).isEqualTo(403);
		assertThat(asCustomer(asPayments, uniqueKey(), body).getStatusCode().value()).isEqualTo(403);
	}

	@Test
	void endpointsNobodyAllowedAreClosed() {
		assertThat(status(asManager, HttpMethod.DELETE, "/api/orders/" + UUID.randomUUID())).isEqualTo(403);
		assertThat(status(asManager, HttpMethod.GET, "/api/whatever")).isEqualTo(403);
	}

	private ResponseEntity<OrderView> asCustomer(RestClient client, String key, Object body) {
		return client.post()
			.uri("/api/orders")
			.header("Idempotency-Key", key)
			.body(body)
			.retrieve()
			.toEntity(OrderView.class);
	}

	private static int status(RestClient client, HttpMethod method, String uri) {
		return client.method(method).uri(uri).retrieve().toBodilessEntity().getStatusCode().value();
	}

	private static int statusWithBody(RestClient client, HttpMethod method, String uri, Object body) {
		return client.method(method).uri(uri).body(body).retrieve().toBodilessEntity().getStatusCode().value();
	}
}
