package com.codeja.master_acdc.ordering.infrastructure.adapters.in.messaging;

import static org.assertj.core.api.Assertions.assertThat;

import java.nio.file.Path;
import java.time.Instant;
import java.util.List;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.json.JsonMapper;

class OrderEventMessageContractTest {
  private static final List<String> EXAMPLES =
      List.of(
          "order-placed",
          "order-payment-started",
          "order-payment-abandoned",
          "order-confirmed",
          "order-cancelled",
          "order-refunded",
          "order-rejected");

  private final JsonMapper json = JsonMapper.builder().build();

  @Test
  @DisplayName("Los ejemplos del contrato se deserializan")
  void should_deserialize_every_example_when_contract_is_current() throws Exception {
    for (String example : EXAMPLES) {
      OrderEventMessage message = read(example);

      assertThat(message.eventId()).isNotNull();
      assertThat(message.type()).isNotBlank();
      assertThat(message.version()).isEqualTo(1);
      assertThat(message.occurredAt()).isNotNull();
      assertThat(message.orderId()).isNotNull();
      assertThat(message.payload()).isNotNull();
    }
  }

  @Test
  @DisplayName("La creación mapea los datos personales que guardan las vistas")
  void should_map_customer_and_lines_when_creation_includes_them() throws Exception {
    OrderEventMessage message = read("order-placed");

    assertThat(message.payload()).isNotNull();
    assertThat(message.payload().path("customerId").asText()).isNotBlank();
    assertThat(message.payload().path("customerName").asText()).isEqualTo("Cliente Ejemplo");
    assertThat(Instant.parse(message.payload().path("placedAt").asText()))
        .isEqualTo(message.occurredAt());
    assertThat(message.payload().path("lines")).hasSize(2);
    assertThat(message.payload().path("lines").get(0).path("productName").asText())
        .isEqualTo("Teclado mecánico");
  }

  @Test
  @DisplayName("La confirmación deserializa el importe como decimal exacto")
  void should_map_exact_amount_when_confirmation_includes_it() throws Exception {
    OrderEventMessage message = read("order-confirmed");

    assertThat(message.payload()).isNotNull();
    assertThat(message.payload().path("fixedAmount").decimalValue()).isEqualByComparingTo("25.30");
  }

  @Test
  @DisplayName("El rechazo deserializa saga y líneas ignorando lo que no usa")
  void should_deserialize_rejection_when_payload_includes_saga_and_reason() throws Exception {
    OrderEventMessage message = read("order-rejected");

    assertThat(message.type()).isEqualTo("OrderRejected");
    assertThat(message.payload()).isNotNull();
    assertThat(message.payload().path("toStatus").asText()).isEqualTo("REJECTED");
    assertThat(message.payload().path("lines")).hasSize(1);
    assertThat(message.payload().path("lines").get(0).path("productId").asText()).isNotBlank();
    assertThat(message.payload().path("lines").get(0).path("quantity").asInt()).isEqualTo(2);
  }

  private OrderEventMessage read(String example) throws Exception {
    return json.readValue(
        java.nio.file.Files.readString(Path.of("api", "events", example + ".v1.example.json")),
        OrderEventMessage.class);
  }
}
