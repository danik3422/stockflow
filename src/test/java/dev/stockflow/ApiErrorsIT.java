package dev.stockflow;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.stream.IntStream;
import java.util.stream.Stream;

import dev.stockflow.inventory.Inventory;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.core.ParameterizedTypeReference;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;

/** Every error is an RFC 9457 problem response with the right status and no internals leaked. */
class ApiErrorsIT extends IntegrationTest {

	private static final ParameterizedTypeReference<Map<String, Object>> JSON_OBJECT = new ParameterizedTypeReference<>() {
	};

	static Stream<Arguments> invalidOrders() {
		var tooManyLines = IntStream.range(0, 51).mapToObj(i -> line("SKU-" + i, 1)).toList();
		return Stream.of(
				Arguments.of("no lines", List.of(), HttpStatus.BAD_REQUEST),
				Arguments.of("zero quantity", List.of(line("A", 0)), HttpStatus.BAD_REQUEST),
				Arguments.of("negative quantity", List.of(line("A", -1)), HttpStatus.BAD_REQUEST),
				Arguments.of("quantity over limit", List.of(line("A", 10_001)), HttpStatus.BAD_REQUEST),
				Arguments.of("blank sku", List.of(line(" ", 1)), HttpStatus.BAD_REQUEST),
				Arguments.of("sku longer than 64", List.of(line("X".repeat(65), 1)), HttpStatus.BAD_REQUEST),
				// "A:1;B" x2 and "A" x1 + "B" x2 used to share a request fingerprint
				Arguments.of("sku with separators", List.of(line("A:1;B", 2)), HttpStatus.BAD_REQUEST),
				Arguments.of("sku with markup", List.of(line("<b>", 1)), HttpStatus.BAD_REQUEST),
				Arguments.of("51 lines", tooManyLines, HttpStatus.BAD_REQUEST),
				Arguments.of("unknown sku", List.of(line("NOPE-" + uniqueKey(), 1)), HttpStatus.UNPROCESSABLE_CONTENT));
	}

	@ParameterizedTest(name = "{0} -> {2}")
	@MethodSource("invalidOrders")
	void invalidOrderIsRejected(String description, List<Map<String, Object>> lines, HttpStatus expected) {
		var response = http.post()
			.uri("/api/orders")
			.header("Idempotency-Key", uniqueKey())
			.body(Map.of("lines", lines))
			.retrieve()
			.toEntity(JSON_OBJECT);

		assertProblem(response, expected);
	}

	/** From the security audit: stock near the int limit made releasing a reservation overflow. */
	@Test
	void restockBeyondTheStockLimitIsRefused() {
		var sku = givenProduct(Inventory.MAX_STOCK_PER_SKU - 10);

		var response = asStaff.post()
			.uri("/api/inventory/{sku}/restock", sku)
			.body(Map.of("quantity", 11))
			.retrieve()
			.toEntity(JSON_OBJECT);

		assertProblem(response, HttpStatus.UNPROCESSABLE_CONTENT);
		assertThat(inventory.level(sku).orElseThrow().available()).isEqualTo(Inventory.MAX_STOCK_PER_SKU - 10);
	}

	@Test
	void missingIdempotencyKeyIsBadRequest() {
		var response = http.post()
			.uri("/api/orders")
			.body(Map.of("lines", List.of(line("A", 1))))
			.retrieve()
			.toEntity(JSON_OBJECT);

		assertProblem(response, HttpStatus.BAD_REQUEST);
	}

	@Test
	void tooLongIdempotencyKeyIsBadRequest() {
		var response = http.post()
			.uri("/api/orders")
			.header("Idempotency-Key", "k".repeat(101))
			.body(Map.of("lines", List.of(line("A", 1))))
			.retrieve()
			.toEntity(JSON_OBJECT);

		assertProblem(response, HttpStatus.BAD_REQUEST);
	}

	@Test
	void unknownOrderIsNotFound() {
		var response = http.get().uri("/api/orders/{id}", UUID.randomUUID()).retrieve().toEntity(JSON_OBJECT);

		assertProblem(response, HttpStatus.NOT_FOUND);
	}

	@Test
	void malformedOrderIdIsBadRequest() {
		var response = http.get().uri("/api/orders/not-a-uuid").retrieve().toEntity(JSON_OBJECT);

		assertProblem(response, HttpStatus.BAD_REQUEST);
	}

	@Test
	void unknownSkuIsNotFound() {
		var response = http.get().uri("/api/inventory/{sku}", uniqueSku()).retrieve().toEntity(JSON_OBJECT);

		assertProblem(response, HttpStatus.NOT_FOUND);
	}

	@Test
	void restockingUnknownSkuIsNotFound() {
		var response = asStaff.post()
			.uri("/api/inventory/{sku}/restock", uniqueSku())
			.body(Map.of("quantity", 1))
			.retrieve()
			.toEntity(JSON_OBJECT);

		assertProblem(response, HttpStatus.NOT_FOUND);
	}

	@Test
	void negativeReorderPointIsBadRequest() {
		var response = asStaff.put()
			.uri("/api/inventory/{sku}/reorder-point", givenProduct(1))
			.body(Map.of("reorderPoint", -1))
			.retrieve()
			.toEntity(JSON_OBJECT);

		assertProblem(response, HttpStatus.BAD_REQUEST);
	}

	@Test
	void duplicateSkuIsConflictWithoutLeakingSql() {
		var sku = givenProduct(1);

		var response = asStaff.post()
			.uri("/api/inventory")
			.body(Map.of("sku", sku, "name", "Again", "quantity", 1, "reorderPoint", 0))
			.retrieve()
			.toEntity(JSON_OBJECT);

		assertProblem(response, HttpStatus.CONFLICT);
		assertThat(response.getBody().get("detail").toString()).isEqualTo("SKU already exists: " + sku)
			.doesNotContainIgnoringCase("sql");
	}

	@ParameterizedTest(name = "{0}")
	@ValueSource(strings = { "sku=A&from=2026-03-02&to=2026-03-01", "sku=A&from=2025-01-01&to=2026-01-02",
			"sku=A&from=yesterday&to=2026-03-01", "from=2026-03-01&to=2026-03-02", "sku=&from=2026-03-01&to=2026-03-02" })
	void invalidSalesQueryIsBadRequest(String query) {
		var response = asManager.get().uri("/api/analytics/daily-sales?" + query).retrieve().toEntity(JSON_OBJECT);

		assertProblem(response, HttpStatus.BAD_REQUEST);
	}

	@Test
	void salesQueryOfExactly366DaysIsAllowed() {
		var response = asManager.get()
			.uri("/api/analytics/daily-sales?sku=A&from=2024-01-01&to=2024-12-31")
			.retrieve()
			.toBodilessEntity();

		assertThat(response.getStatusCode()).isEqualTo(HttpStatus.OK);
	}

	private static void assertProblem(ResponseEntity<Map<String, Object>> response, HttpStatus expected) {
		assertThat(response.getStatusCode()).isEqualTo(expected);
		assertThat(response.getHeaders().getContentType()).isEqualTo(MediaType.APPLICATION_PROBLEM_JSON);
		assertThat(response.getBody()).containsEntry("status", expected.value()).containsKey("detail");
	}

	private static Map<String, Object> line(String sku, int quantity) {
		return Map.of("sku", sku, "quantity", quantity);
	}
}
