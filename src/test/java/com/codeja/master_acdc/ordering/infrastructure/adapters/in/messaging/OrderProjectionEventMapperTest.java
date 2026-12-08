package com.codeja.master_acdc.ordering.infrastructure.adapters.in.messaging;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.codeja.master_acdc.ordering.application.OrderProjectionRejectedException;
import com.codeja.master_acdc.ordering.application.port.OrderProjectionEvent;
import com.codeja.master_acdc.ordering.domain.model.OrderStatus;
import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

class OrderProjectionEventMapperTest {
  private static final Instant AT = Instant.parse("2026-12-03T10:15:30Z");
  private static final UUID ORDER = UUID.fromString("1f0a0fbb-2f6a-4b6e-9b42-6f6c2b8f5c11");
  private static final UUID CUSTOMER = UUID.fromString("3c9d8e7f-1a2b-4c3d-8e9f-0a1b2c3d4e5f");
  private static final UUID PRODUCT = UUID.fromString("a1b2c3d4-e5f6-4a7b-8c9d-0e1f2a3b4c5d");
  private static final JsonMapper JSON = JsonMapper.builder().build();

  @Test
  @DisplayName("La creación produce un snapshot completo")
  void should_produce_complete_snapshot_when_creation_arrives() {
    OrderProjectionEvent event = map(placed(1, AT, List.of(line(PRODUCT, "Teclado"))));

    assertThat(event.header().type()).isEqualTo("order.placed.v1");
    assertThat(event.header().orderId()).isEqualTo(ORDER);
    assertThat(event.header().aggregateVersion()).isEqualTo(1);
    assertThat(event.header().occurredAt()).isEqualTo(AT);
    assertThat(event.status()).isEqualTo(OrderStatus.PENDING);
    assertThat(event.fixedAmount()).isEmpty();
    assertThat(event.snapshot())
        .hasValueSatisfying(
            snapshot -> {
              assertThat(snapshot.customerId()).isEqualTo(CUSTOMER);
              assertThat(snapshot.customerName()).isEqualTo("Ana");
              assertThat(snapshot.placedAt()).isEqualTo(AT);
              assertThat(snapshot.imported()).isFalse();
              assertThat(snapshot.lines())
                  .containsExactly(new OrderProjectionEvent.Line(PRODUCT, 2, "Teclado"));
            });
  }

  @Test
  @DisplayName("El inicio de pago no cambia la vista")
  void should_map_only_status_when_payment_starts() {
    OrderProjectionEvent event = transition("OrderPaymentStarted", 2);

    assertThat(event.header().type()).isEqualTo("order.payment-started.v1");
    assertThat(event.status()).isEqualTo(OrderStatus.PAYING);
    assertThat(event.snapshot()).isEmpty();
    assertThat(event.fixedAmount()).isEmpty();
  }

  @Test
  @DisplayName("El abandono de pago no cambia la vista")
  void should_map_only_status_when_payment_is_abandoned() {
    OrderProjectionEvent event = transition("OrderPaymentAbandoned", 3);

    assertThat(event.header().type()).isEqualTo("order.payment-abandoned.v1");
    assertThat(event.status()).isEqualTo(OrderStatus.PENDING);
    assertThat(event.snapshot()).isEmpty();
  }

  @Test
  @DisplayName("La confirmación conserva el importe fijado")
  void should_keep_fixed_amount_when_confirmation_arrives() {
    OrderProjectionEvent event = transition("OrderConfirmed", 4, new BigDecimal("25.30"));

    assertThat(event.header().type()).isEqualTo("order.confirmed.v1");
    assertThat(event.status()).isEqualTo(OrderStatus.PAID);
    assertThat(event.fixedAmount()).contains("25.30");
    assertThat(event.snapshot()).isEmpty();
  }

  @Test
  @DisplayName("La cancelación conserva el estado previo")
  void should_keep_previous_state_when_cancellation_arrives() {
    OrderProjectionEvent event = transition("OrderCancelled", 5);

    assertThat(event.header().type()).isEqualTo("order.cancelled.v1");
    assertThat(event.status()).isEqualTo(OrderStatus.CANCELLED);
    assertThat(event.snapshot()).isEmpty();
  }

  @Test
  void should_preserve_all_decimal_digits_when_deserializing_confirmation_payload() {
    var json = JsonMapper.builder().build();
    String source =
        """
        {
          "eventId": "3bbf34f2-a3b8-48e3-9a48-447c406e78b2",
          "type": "OrderConfirmed",
          "version": 1,
          "occurredAt": "2026-12-07T10:15:30Z",
          "orderId": "1f0a0fbb-2f6a-4b6e-9b42-6f6c2b8f5c11",
          "aggregateVersion": 2,
          "payload": {"fixedAmount": 99999999999999999.99}
        }
        """;
    assertThat(map(json.readValue(source, OrderEventMessage.class)).fixedAmount())
        .contains("99999999999999999.99");
  }

  @Test
  @DisplayName("El reembolso conserva el estado previo")
  void should_keep_previous_state_when_refund_arrives() {
    OrderProjectionEvent event = transition("OrderRefunded", 6);

    assertThat(event.header().type()).isEqualTo("order.refunded.v1");
    assertThat(event.status()).isEqualTo(OrderStatus.REFUNDED);
    assertThat(event.snapshot()).isEmpty();
  }

  @Test
  @DisplayName("El rechazo actualiza el estado sin snapshot ni importe")
  void should_map_rejected_status_when_rejection_arrives() {
    OrderProjectionEvent event = transition("OrderRejected", 2);

    assertThat(event.header().type()).isEqualTo("order.rejected.v1");
    assertThat(event.status()).isEqualTo(OrderStatus.REJECTED);
    assertThat(event.snapshot()).isEmpty();
    assertThat(event.fixedAmount()).isEmpty();
  }

  @Test
  @DisplayName("El ejemplo de rechazo acepta saga y motivo adicionales")
  void should_accept_rejection_example_when_payload_has_extra_fields() throws Exception {
    var json = tools.jackson.databind.json.JsonMapper.builder().build();
    var message =
        json.readValue(
            java.nio.file.Files.readString(
                java.nio.file.Path.of("api", "events", "order-rejected.v1.example.json")),
            OrderEventMessage.class);

    OrderProjectionEvent event = map(message);

    assertThat(event.header().type()).isEqualTo("order.rejected.v1");
    assertThat(event.header().orderId()).isEqualTo(ORDER);
    assertThat(event.header().aggregateVersion()).isEqualTo(2);
    assertThat(event.status()).isEqualTo(OrderStatus.REJECTED);
    assertThat(event.snapshot()).isEmpty();
    assertThat(event.fixedAmount()).isEmpty();
  }

  @Test
  @DisplayName("Versión de contrato no soportada va al topic de fallos sin reintentos")
  void should_reject_when_contract_version_is_not_supported() {
    assertRejected("unsupported-contract-version", versioned(placed(1, AT, lines()), 99));
  }

  @Test
  void should_accept_progress_when_contract_version_is_two() {
    OrderEventMessage message = progressV2();

    assertThat(OrderProjectionEventMapper.toEvent(message)).isEmpty();
  }

  @Test
  void should_reject_lifecycle_when_contract_version_is_two() {
    assertRejected(
        "unsupported-contract-version", versioned(transitionMessage("OrderConfirmed", 2, null), 2));
  }

  @Test
  void should_reject_when_creation_time_differs_from_placement() {
    OrderEventMessage message = placed(1, AT.plusSeconds(1), List.of(line(PRODUCT, "Teclado")));
    var mismatched =
        new OrderEventMessage(
            message.eventId(),
            message.type(),
            1,
            AT,
            message.orderId(),
            1,
            jsonPayload(
                new OrderEventMessage.Payload(
                    CUSTOMER, "Ana", AT.plusSeconds(1), null, null, null, lines())));
    assertRejected("invalid-placed-snapshot", mismatched);
  }

  @Test
  void should_reject_when_creation_has_no_lines() {
    assertRejected("invalid-placed-snapshot", placed(1, AT, List.of()));
  }

  @Test
  void should_reject_when_creation_repeats_a_product() {
    assertRejected(
        "duplicate-snapshot-product",
        placed(1, AT, List.of(line(PRODUCT, "Teclado"), line(PRODUCT, "Ratón"))));
  }

  @Test
  void should_reject_when_transition_has_creation_version() {
    assertRejected("invalid-transition-version", transitionMessage("OrderCancelled", 1, null));
  }

  @Test
  void should_ignore_unknown_type_when_event_is_not_projected() {
    OrderEventMessage unknown =
        new OrderEventMessage(
            UUID.randomUUID(), "OrderImported", 1, AT, ORDER, 1, payload(1, null, lines()));

    assertThat(OrderProjectionEventMapper.toEvent(unknown)).isEmpty();
  }

  private void assertRejected(String code, OrderEventMessage message) {
    assertThatThrownBy(() -> OrderProjectionEventMapper.toEvent(message))
        .isInstanceOfSatisfying(
            OrderProjectionRejectedException.class,
            rejected -> assertThat(rejected.code()).isEqualTo(code));
  }

  private OrderEventMessage progressV2() {
    try {
      return JSON.treeToValue(
          JSON.readTree(
              java.nio.file.Path.of("api/events/order-checkout-progressed.v2.example.json")
                  .toFile()),
          OrderEventMessage.class);
    } catch (tools.jackson.core.JacksonException failure) {
      throw new IllegalStateException("could not read the v2 progress example", failure);
    }
  }

  private OrderProjectionEvent transition(String type, int version) {
    return transition(type, version, null);
  }

  private OrderProjectionEvent transition(String type, int version, BigDecimal fixedAmount) {
    return map(transitionMessage(type, version, fixedAmount));
  }

  private OrderProjectionEvent map(OrderEventMessage message) {
    return OrderProjectionEventMapper.toEvent(message).orElseThrow();
  }

  private OrderEventMessage transitionMessage(String type, int version, BigDecimal fixedAmount) {
    return new OrderEventMessage(
        UUID.randomUUID(), type, 1, AT, ORDER, version, payload(version, fixedAmount, lines()));
  }

  private OrderEventMessage placed(
      int aggregateVersion, Instant occurredAt, List<OrderEventMessage.Line> lines) {
    return new OrderEventMessage(
        UUID.randomUUID(),
        "OrderPlaced",
        1,
        occurredAt,
        ORDER,
        aggregateVersion,
        jsonPayload(
            new OrderEventMessage.Payload(CUSTOMER, "Ana", occurredAt, null, null, null, lines)));
  }

  private OrderEventMessage versioned(OrderEventMessage message, int version) {
    return new OrderEventMessage(
        message.eventId(),
        message.type(),
        version,
        message.occurredAt(),
        message.orderId(),
        message.aggregateVersion(),
        message.payload());
  }

  private JsonNode payload(
      int version, BigDecimal fixedAmount, List<OrderEventMessage.Line> lines) {
    return jsonPayload(
        new OrderEventMessage.Payload(
            CUSTOMER, "Ana", version == 1 ? AT : null, "PAYING", "PAID", fixedAmount, lines));
  }

  private static JsonNode jsonPayload(OrderEventMessage.Payload payload) {
    return JsonMapper.builder().build().valueToTree(payload);
  }

  private List<OrderEventMessage.Line> lines() {
    return List.of(line(PRODUCT, "Teclado"));
  }

  private static OrderEventMessage.Line line(UUID product, String name) {
    return new OrderEventMessage.Line(product, 2, name);
  }
}
