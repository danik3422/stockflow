package dev.stockflow.analytics.internal;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.time.Instant;
import java.util.List;
import java.util.UUID;

import dev.stockflow.orders.OrderLineView;
import dev.stockflow.orders.OrderStatus;
import dev.stockflow.orders.OrderStatusChanged;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.json.JsonMapper;

/** The analytics module reads the JSON the orders module writes, without sharing its classes. */
class OrderEventContractTest {

	private final JsonMapper json = JsonMapper.builder().build();

	@Test
	void readsTheEventPublishedByTheOrdersModule() {
		var published = new OrderStatusChanged(UUID.randomUUID(), OrderStatus.NEW, OrderStatus.RESERVED, null,
				List.of(new OrderLineView("PALLET-EU", 3)), Instant.parse("2026-12-04T10:15:30Z"));

		var read = json.readValue(json.writeValueAsString(published), OrderEvent.class);

		assertThat(read).isEqualTo(new OrderEvent(published.orderId(), "RESERVED",
				List.of(new OrderEvent.Line("PALLET-EU", 3)), published.occurredAt()));
	}

	/** The topic is input like any other: a forged event cannot write huge numbers or long text. */
	@ParameterizedTest
	@ValueSource(strings = { "{\"sku\":\"A\",\"quantity\":2147483647}", "{\"sku\":\"A\",\"quantity\":0}",
			"{\"sku\":\"%s\",\"quantity\":1}", "{\"sku\":\"A\\u0007\",\"quantity\":1}" })
	void rejectsImplausibleLines(String line) {
		var event = """
				{"orderId":"%s","to":"RESERVED","lines":[%s],"occurredAt":"2026-12-04T10:15:30Z"}
				""".formatted(UUID.randomUUID(), line.formatted("X".repeat(65)));

		assertThatThrownBy(() -> json.readValue(event, OrderEvent.class)).isInstanceOf(JacksonException.class);
	}

	@Test
	void rejectsEventsWithoutRequiredFields() {
		assertThatThrownBy(() -> json.readValue("{\"orderId\":\"%s\",\"to\":\"RESERVED\"}".formatted(UUID.randomUUID()),
				OrderEvent.class))
			.isInstanceOf(JacksonException.class);
	}
}
