package com.codeja.master_acdc.catalog.infrastructure.adapters.in.messaging;

import static org.assertj.core.api.Assertions.assertThat;

import com.codeja.master_acdc.catalog.domain.model.ProjectOrderEventCommand;
import com.codeja.master_acdc.catalog.domain.model.ProjectOrderEventCommand.SalesAction;
import java.io.InputStream;
import java.util.Arrays;
import java.util.List;
import java.util.UUID;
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
  private static final UUID FIRST_PRODUCT = UUID.fromString("a1b2c3d4-e5f6-4a7b-8c9d-0e1f2a3b4c5d");
  private static final UUID SECOND_PRODUCT =
      UUID.fromString("b2c3d4e5-f6a7-4b8c-9d0e-1f2a3b4c5d6e");

  private final JsonMapper json = JsonMapper.builder().build();

  @Test
  void should_deserialize_every_example_when_contract_is_current() throws Exception {
    for (String example : EXAMPLES) {
      OrderEventMessage message = read(example);

      assertThat(message.eventId()).isNotNull();
      assertThat(message.type()).isNotBlank();
      assertThat(message.version()).isEqualTo(1);
      assertThat(message.occurredAt()).isNotNull();
      assertThat(message.payload()).isNotNull();
    }
  }

  @Test
  void should_tolerate_extra_fields_when_contract_evolves() throws Exception {
    String jsonText =
        """
        {"eventId":"0b8f6c1e-6f0a-4f43-9d0c-2a1f4f1f6a55","type":"OrderPlaced","version":1,
         "occurredAt":"2026-12-03T10:15:30Z","orderId":"1f0a0fbb-2f6a-4b6e-9b42-6f6c2b8f5c11",
         "aggregateVersion":1,"extra":"value",
         "payload":{"customerId":"3c9d8e7f-1a2b-4c3d-8e9f-0a1b2c3d4e5f","newField":true,
                    "lines":[{"productId":"a1b2c3d4-e5f6-4a7b-8c9d-0e1f2a3b4c5d","quantity":2}]}}
        """;

    OrderEventMessage message = json.readValue(jsonText, OrderEventMessage.class);

    assertThat(message.type()).isEqualTo("OrderPlaced");
    assertThat(message.payload()).isNotNull();
  }

  @Test
  void should_ignore_unknown_type_when_event_is_not_projected() throws Exception {
    OrderEventMessage message = read("order-placed");
    OrderEventMessage unknown =
        new OrderEventMessage(
            message.eventId(),
            "OrderImported",
            message.version(),
            message.occurredAt(),
            message.orderId(),
            message.aggregateVersion(),
            message.payload());

    assertThat(OrderEventMessageMapper.toCommand(unknown)).isEmpty();
  }

  @Test
  @DisplayName("El mensaje ignora los datos personales")
  void should_not_map_personal_data_when_order_placed_includes_customer() throws Exception {
    OrderEventMessage message = read("order-placed");

    assertThat(componentNames(OrderEventMessage.class))
        .doesNotContain("customerId", "customerName");
    assertThat(componentNames(OrderEventMessage.Payload.class))
        .doesNotContain("customerId", "customerName");
    assertThat(message.payload()).isNotNull();
  }

  @Test
  @DisplayName("La creación no proyecta datos personales")
  void should_project_only_product_and_quantity_when_creation_includes_customer() throws Exception {
    ProjectOrderEventCommand command =
        OrderEventMessageMapper.toCommand(read("order-placed")).orElseThrow();

    assertThat(command.action()).isEqualTo(SalesAction.RESERVE);
    assertThat(command.lines())
        .containsExactly(
            new ProjectOrderEventCommand.Line(FIRST_PRODUCT, 2),
            new ProjectOrderEventCommand.Line(SECOND_PRODUCT, 1));
  }

  @Test
  @DisplayName("Catálogo acepta el ejemplo de rechazo")
  void should_map_release_when_canonical_rejection_example_arrives() throws Exception {
    String withExtras =
        readText("order-rejected")
            .replace(
                "\"aggregateVersion\": 2,", "\"aggregateVersion\": 2, \"traceId\": \"traza-1\",");
    OrderEventMessage message = json.readValue(withExtras, OrderEventMessage.class);

    ProjectOrderEventCommand command = OrderEventMessageMapper.toCommand(message).orElseThrow();

    assertThat(command.action()).isEqualTo(SalesAction.RELEASE);
    assertThat(command.lines())
        .containsExactly(new ProjectOrderEventCommand.Line(FIRST_PRODUCT, 2));
  }

  private OrderEventMessage read(String example) throws Exception {
    try (InputStream stream =
        getClass().getResourceAsStream("/events/" + example + ".v1.example.json")) {
      assertThat(stream).isNotNull();
      return json.readValue(stream, OrderEventMessage.class);
    }
  }

  @Test
  void should_ignore_progress_when_receiving_additive_checkout_contract() throws Exception {
    var message = read("order-checkout-progressed");
    assertThat(message.type()).isEqualTo("OrderCheckoutProgressed");
    assertThat(OrderEventMessageMapper.toCommand(message)).isEmpty();
  }

  private String readText(String example) throws Exception {
    try (InputStream stream =
        getClass().getResourceAsStream("/events/" + example + ".v1.example.json")) {
      assertThat(stream).isNotNull();
      return new String(stream.readAllBytes(), java.nio.charset.StandardCharsets.UTF_8);
    }
  }

  private List<String> componentNames(Class<?> type) {
    return Arrays.stream(type.getRecordComponents()).map(component -> component.getName()).toList();
  }
}
