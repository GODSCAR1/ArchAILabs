package com.codeja.master_acdc.ordering.infrastructure.adapters.out.events;

import static com.codeja.master_acdc.ordering.OrderFixtures.CREATION;
import static com.codeja.master_acdc.ordering.OrderFixtures.NOW;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.codeja.master_acdc.ordering.domain.checkout.CheckoutFailureReason;
import com.codeja.master_acdc.ordering.domain.checkout.OrderRejection;
import com.codeja.master_acdc.ordering.domain.event.OrderCancelled;
import com.codeja.master_acdc.ordering.domain.event.OrderConfirmed;
import com.codeja.master_acdc.ordering.domain.event.OrderEvent;
import com.codeja.master_acdc.ordering.domain.event.OrderPaymentAbandoned;
import com.codeja.master_acdc.ordering.domain.event.OrderPaymentStarted;
import com.codeja.master_acdc.ordering.domain.event.OrderRefunded;
import com.codeja.master_acdc.ordering.domain.event.OrderRejected;
import com.codeja.master_acdc.ordering.domain.model.Order;
import com.codeja.master_acdc.ordering.domain.model.OrderConfirmation;
import com.codeja.master_acdc.ordering.domain.model.OrderCreation;
import com.codeja.master_acdc.ordering.domain.model.OrderLine;
import com.codeja.master_acdc.ordering.domain.model.OrderStatus;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.json.JsonMapper;

class OrderEventMapperTest {
  private static final JsonMapper JSON = JsonMapper.builder().build();
  private final UUID product = UUID.randomUUID();

  @Test
  void should_write_stable_types_and_metadata_when_mapping_every_transition() {
    var placed = Order.place(UUID.randomUUID(), List.of(new OrderLine(product, 2)), CREATION);
    UUID orderId = placed.id();
    List<OrderLine> lines = placed.lines();
    var amount = new java.math.BigDecimal("25.30");
    var events = historicalEvents(placed, lines, amount);
    var rows = events.stream().map(OrderEventMapper::toRow).toList();
    assertThat(rows)
        .extracting(OrderEventRow::type)
        .containsExactly(
            "order.placed.v1",
            "order.payment-started.v1",
            "order.payment-abandoned.v1",
            "order.payment-started.v1",
            "order.confirmed.v1",
            "order.refunded.v1");
    assertThat(rows).extracting(OrderEventRow::version).containsExactly(1, 2, 3, 4, 5, 6);
    rows.forEach(
        row -> {
          var payload = JSON.readTree(row.payload());
          assertThat(row.aggregateId()).isEqualTo(orderId);
          assertThat(row.occurredAt()).isEqualTo(NOW);
          assertThat(payload.path("orderId").asText()).isEqualTo(orderId.toString());
          assertThat(payload.path("aggregateVersion").asInt()).isEqualTo(row.version());
          assertThat(payload.path("occurredAt").asText()).isEqualTo(NOW.toString());
          assertThat(payload.path("type").asText())
              .isEqualTo(row.type())
              .doesNotContain("Order", "com.");
        });
    var confirmed = JSON.readTree(rows.get(4).payload());
    assertThat(confirmed.path("productIds").get(0).asText()).isEqualTo(product.toString());
    assertThat(confirmed.path("fromStatus").asText()).isEqualTo("PAYING");
    assertThat(confirmed.path("toStatus").asText()).isEqualTo("PAID");
    assertThat(confirmed.path("fixedAmount").decimalValue()).isEqualByComparingTo("25.30");
  }

  private static List<OrderEvent> historicalEvents(
      Order placed, List<OrderLine> lines, java.math.BigDecimal amount) {
    UUID orderId = placed.id();
    return List.of(
        placed.pullEvents().getFirst(),
        new OrderPaymentStarted(orderId, 2, NOW),
        new OrderPaymentAbandoned(orderId, 3, NOW),
        new OrderPaymentStarted(orderId, 4, NOW),
        new OrderConfirmed(
            orderId, lines, 5, NOW, new OrderConfirmation(amount, OrderStatus.PAYING)),
        new OrderRefunded(orderId, lines, 6, NOW, OrderStatus.PAID));
  }

  @Test
  void should_preserve_lines_and_previous_state_when_mapping_cancellation() {
    for (boolean paid : List.of(false, true)) {
      var order = Order.place(UUID.randomUUID(), List.of(new OrderLine(product, 2)), CREATION);
      // El mapper sigue admitiendo cancelaciones PAID del historial anterior.
      var event =
          new com.codeja.master_acdc.ordering.domain.event.OrderCancelled(
              order.id(),
              order.lines(),
              paid ? 4 : 2,
              NOW,
              paid ? OrderStatus.PAID : OrderStatus.PENDING);
      var row = OrderEventMapper.toRow(event);
      var payload = JSON.readTree(row.payload());
      assertThat(row.type()).isEqualTo("order.cancelled.v1");
      assertThat(row.version()).isEqualTo(paid ? 4 : 2);
      assertThat(payload.path("fromStatus").asText()).isEqualTo(paid ? "PAID" : "PENDING");
      assertThat(payload.path("toStatus").asText()).isEqualTo("CANCELLED");
      assertThat(payload.path("lines").get(0).path("productId").asText())
          .isEqualTo(product.toString());
      assertThat(payload.path("lines").get(0).path("quantity").asInt()).isEqualTo(2);
    }
  }

  @Test
  void should_include_explicit_null_names_when_creation_names_are_missing() {
    var order = Order.place(UUID.randomUUID(), List.of(new OrderLine(product, 2)), CREATION);
    var payload = JSON.readTree(OrderEventMapper.toRow(order.pullEvents().getFirst()).payload());
    assertThat(payload.has("customerName")).isTrue();
    assertThat(payload.path("customerName").isNull()).isTrue();
    assertThat(payload.path("lines").get(0).has("productName")).isTrue();
    assertThat(payload.path("lines").get(0).path("productName").isNull()).isTrue();
    assertThat(payload.path("placedAt").asText()).isEqualTo(NOW.toString());
  }

  @Test
  void should_capture_available_names_when_mapping_creation() {
    var creation = new OrderCreation("Cliente", Map.of(product, "Producto"), NOW);
    var order = Order.place(UUID.randomUUID(), List.of(new OrderLine(product, 2)), creation);
    var payload = JSON.readTree(OrderEventMapper.toRow(order.pullEvents().getFirst()).payload());
    assertThat(payload.path("customerId").asText()).isEqualTo(order.customerId().toString());
    assertThat(payload.path("customerName").asText()).isEqualTo("Cliente");
    assertThat(payload.path("lines").get(0).path("productName").asText()).isEqualTo("Producto");
  }

  @Test
  void should_keep_previous_fields_when_confirmation_has_fixed_amount() {
    var amount = new java.math.BigDecimal("25.30");
    var row =
        OrderEventMapper.toRow(
            new OrderConfirmed(
                UUID.randomUUID(),
                List.of(new OrderLine(product, 2)),
                3,
                NOW,
                new OrderConfirmation(amount, OrderStatus.PAYING)));
    var payload = JSON.readTree(row.payload());
    assertThat(row.type()).isEqualTo("order.confirmed.v1");
    assertThat(row.version()).isEqualTo(3);
    assertThat(payload.path("orderId").asText()).isEqualTo(row.aggregateId().toString());
    assertThat(payload.path("occurredAt").asText()).isEqualTo(NOW.toString());
    assertThat(payload.path("productIds").get(0).asText()).isEqualTo(product.toString());
    assertThat(payload.path("fromStatus").asText()).isEqualTo("PAYING");
    assertThat(payload.path("toStatus").asText()).isEqualTo("PAID");
    assertThat(payload.path("fixedAmount").isNumber()).isTrue();
    assertThat(payload.path("fixedAmount").decimalValue()).isEqualByComparingTo(amount);
  }

  @Test
  void should_omit_fixed_amount_when_confirmation_is_legacy() {
    var row =
        OrderEventMapper.toRow(
            new OrderConfirmed(
                UUID.randomUUID(), List.of(new OrderLine(product, 2)), 3, NOW, null));
    var payload = JSON.readTree(row.payload());
    assertThat(payload.has("fixedAmount")).isFalse();
    assertThat(payload.path("toStatus").asText()).isEqualTo("PAID");
  }

  @Test
  @DisplayName("El rechazo escribe motivo y líneas")
  void should_write_saga_and_reason_when_mapping_rejection() {
    UUID saga = UUID.randomUUID();
    var event =
        new OrderRejected(
            UUID.randomUUID(),
            List.of(new OrderLine(product, 2)),
            2,
            NOW,
            new OrderRejection(saga, CheckoutFailureReason.INSUFFICIENT_STOCK));
    var row = OrderEventMapper.toRow(event);
    var payload = JSON.readTree(row.payload());
    assertThat(row.type()).isEqualTo("order.rejected.v1");
    assertThat(row.version()).isEqualTo(2);
    assertThat(payload.path("fromStatus").asText()).isEqualTo("PENDING");
    assertThat(payload.path("toStatus").asText()).isEqualTo("REJECTED");
    assertThat(payload.path("sagaId").asText()).isEqualTo(saga.toString());
    assertThat(payload.path("reason").asText()).isEqualTo("INSUFFICIENT_STOCK");
    assertThat(payload.path("lines").get(0).path("productId").asText())
        .isEqualTo(product.toString());
    assertThat(payload.path("lines").get(0).path("quantity").asInt()).isEqualTo(2);
  }

  @Test
  void should_accept_old_representations_without_inventing_metadata_when_consuming_old_events() {
    String id = UUID.randomUUID().toString();
    var confirmed =
        JSON.readValue("{\"orderId\":\"" + id + "\",\"lines\":[]}", OrderConfirmed.class);
    var cancelled =
        JSON.readValue("{\"orderId\":\"" + id + "\",\"lines\":[]}", OrderCancelled.class);
    assertThat(confirmed.aggregateVersion()).isNull();
    assertThat(confirmed.occurredAt()).isNull();
    assertThat(cancelled.aggregateVersion()).isNull();
    assertThat(cancelled.occurredAt()).isNull();
    assertThat(cancelled.fromStatus()).isNull();
    for (OrderEvent event : List.of(confirmed, cancelled)) {
      assertThatThrownBy(() -> OrderEventMapper.toRow(event))
          .isInstanceOf(IllegalArgumentException.class);
    }
  }
}
