package dev.stockflow;

import java.util.UUID;

import dev.stockflow.inventory.Inventory;
import org.junit.jupiter.api.BeforeEach;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.context.annotation.Import;
import org.springframework.http.HttpStatusCode;
import org.springframework.web.client.RestClient;

/**
 * Base class: full application on a random port against containerized PostgreSQL and Kafka. All
 * subclasses share one Spring context, so containers start once per test run. Each test uses its
 * own SKUs and idempotency keys instead of cleaning tables.
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@Import(TestcontainersConfiguration.class)
public abstract class IntegrationTest {

	@LocalServerPort
	private int port;

	@Autowired
	protected Inventory inventory;

	protected RestClient http;

	@BeforeEach
	void setUpClient() {
		http = RestClient.builder()
			.baseUrl("http://localhost:" + port)
			.defaultStatusHandler(HttpStatusCode::isError, (request, response) -> {
				// Let tests assert on 4xx/5xx instead of throwing.
			})
			.build();
	}

	protected static String uniqueSku() {
		return "SKU-" + UUID.randomUUID().toString().substring(0, 8);
	}

	protected static String uniqueKey() {
		return UUID.randomUUID().toString();
	}
}
