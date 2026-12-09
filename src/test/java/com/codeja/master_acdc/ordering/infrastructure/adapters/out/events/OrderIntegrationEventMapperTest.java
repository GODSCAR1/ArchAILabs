package com.codeja.master_acdc.ordering.infrastructure.adapters.out.events;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.codeja.master_acdc.ordering.domain.checkout.CheckoutFailureReason;
import com.codeja.master_acdc.ordering.domain.checkout.OrderRejection;
import com.codeja.master_acdc.ordering.domain.event.OrderCancelled;
import com.codeja.master_acdc.ordering.domain.event.OrderConfirmed;
import com.codeja.master_acdc.ordering.domain.event.OrderEvent;
import com.codeja.master_acdc.ordering.domain.event.OrderPaymentAbandoned;
import com.codeja.master_acdc.ordering.domain.event.OrderPaymentStarted;
import com.codeja.master_acdc.ordering.domain.event.OrderPlaced;
import com.codeja.master_acdc.ordering.domain.event.OrderRefunded;
import com.codeja.master_acdc.ordering.domain.event.OrderRejected;
import com.codeja.master_acdc.ordering.domain.model.OrderConfirmation;
import com.codeja.master_acdc.ordering.domain.model.OrderCreation;
import com.codeja.master_acdc.ordering.domain.model.OrderLine;
import com.codeja.master_acdc.ordering.domain.model.OrderStatus;
import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

class OrderIntegrationEventMapperTest {
  private static final Instant NOW = Instant.parse("2026-12-03T10:00:00Z");
  private static final UUID ORDER = UUID.fromString("1f0a0fbb-2f6a-4b6e-9b42-6f6c2b8f5c11");
  private static final UUID CUSTOMER = UUID.fromString("3c9d8e7f-1a2b-4c3d-8e9f-0a1b2c3d4e5f");
  private static final UUID PRODUCT = UUID.fromString("a1b2c3d4-e5f6-4a7b-8c9d-0e1f2a3b4c5d");
  private static final List<OrderLine> LINES = List.of(new OrderLine(PRODUCT, 2));

  @Test
  void should_translate_every_contract_type_when_mapping_real_events() {
    var placed =
        new OrderPlaced(
            ORDER,
            CUSTOMER,
            1,
            new OrderCreation("Cliente", Map.of(PRODUCT, "Producto"), NOW),
            LINES);
    var started = new OrderPaymentStarted(ORDER, 2, NOW);
    var abandoned = new OrderPaymentAbandoned(ORDER, 3, NOW);
    var confirmed =
        new OrderConfirmed(
            ORDER,
            LINES,
            4,
            NOW,
            new OrderConfirmation(new BigDecimal("25.30"), OrderStatus.PAYING));
    var cancelled = new OrderCancelled(ORDER, LINES, 5, NOW, OrderStatus.PAID);
    var refunded = new OrderRefunded(ORDER, LINES, 6, NOW, OrderStatus.PAID);
    assertMessage(placed, "OrderPlaced", 1);
    assertMessage(started, "OrderPaymentStarted", 2);
    assertMessage(abandoned, "OrderPaymentAbandoned", 3);
    assertMessage(confirmed, "OrderConfirmed", 4);
    assertMessage(cancelled, "OrderCancelled", 5);
    assertMessage(refunded, "OrderRefunded", 6);
  }

  @Test
  void should_write_decimal_amount_and_integer_quantity_when_mapping_confirmation() {
    var message =
        OrderIntegrationEventMapper.message(
            new OrderConfirmed(
                ORDER,
                LINES,
                4,
                NOW,
                new OrderConfirmation(new BigDecimal("25.30"), OrderStatus.PAYING)),
            UUID.randomUUID());
    assertThat(message).isNotNull();
    var payload = message.path("payload");
    assertThat(payload.path("fixedAmount").isNumber()).isTrue();
    assertThat(payload.path("fixedAmount").decimalValue()).isEqualByComparingTo("25.30");
    assertThat(payload.path("lines").get(0).path("quantity").isInt()).isTrue();
    assertThat(payload.path("fromStatus").asText()).isEqualTo("PAYING");
    assertThat(payload.path("toStatus").asText()).isEqualTo("PAID");
  }

  @Test
  void should_reject_confirmation_when_fixed_amount_is_missing() {
    var event = new OrderConfirmed(ORDER, LINES, 4, NOW, null);
    assertThatThrownBy(() -> OrderIntegrationEventMapper.message(event, UUID.randomUUID()))
        .isInstanceOf(IllegalArgumentException.class);
  }

  @Test
  @DisplayName("El reembolso publica su sobre con líneas")
  void should_write_refund_envelope_when_event_is_a_refund() {
    var event = new OrderRefunded(ORDER, LINES, 6, NOW, OrderStatus.PAID);
    var message = OrderIntegrationEventMapper.message(event, UUID.randomUUID());
    assertThat(message).isNotNull();
    assertThat(message.path("type").asText()).isEqualTo("OrderRefunded");
    var payload = message.path("payload");
    assertThat(payload.path("toStatus").asText()).isEqualTo("REFUNDED");
    assertThat(payload.path("fromStatus").asText()).isEqualTo("PAID");
    assertThat(payload.path("lines").get(0).path("productId").asText())
        .isEqualTo(PRODUCT.toString());
    assertThat(payload.path("lines").get(0).path("quantity").asInt()).isEqualTo(2);
    assertThat(payload.has("fixedAmount")).isFalse();
  }

  @Test
  @DisplayName("Reembolso sin líneas revierte la transacción")
  void should_reject_refund_when_lines_are_empty() {
    var event = new OrderRefunded(ORDER, List.of(), 6, NOW, OrderStatus.PAID);
    assertThatThrownBy(() -> OrderIntegrationEventMapper.message(event, UUID.randomUUID()))
        .isInstanceOf(IllegalArgumentException.class);
  }

  @Test
  @DisplayName("Rechazo local publica el contrato v1 existente")
  void should_write_rejection_envelope_when_event_is_a_rejection() {
    var saga = UUID.randomUUID();
    var event =
        new OrderRejected(
            ORDER,
            LINES,
            2,
            NOW,
            new OrderRejection(saga, CheckoutFailureReason.INSUFFICIENT_STOCK));
    var message = OrderIntegrationEventMapper.message(event, UUID.randomUUID());
    assertThat(message).isNotNull();
    assertThat(message.path("type").asText()).isEqualTo("OrderRejected");
    assertThat(message.path("aggregateVersion").asInt()).isEqualTo(2);
    var payload = message.path("payload");
    assertThat(payload.path("fromStatus").asText()).isEqualTo("PENDING");
    assertThat(payload.path("toStatus").asText()).isEqualTo("REJECTED");
    assertThat(payload.path("sagaId").asText()).isEqualTo(saga.toString());
    assertThat(payload.path("reason").asText()).isEqualTo("INSUFFICIENT_STOCK");
    assertThat(payload.path("lines").get(0).path("productId").asText())
        .isEqualTo(PRODUCT.toString());
  }

  private void assertMessage(OrderEvent event, String type, int aggregateVersion) {
    UUID eventId = UUID.randomUUID();
    var message = OrderIntegrationEventMapper.message(event, eventId);
    assertThat(message).isNotNull();
    assertThat(message.path("eventId").asText()).isEqualTo(eventId.toString());
    assertThat(message.path("type").asText()).isEqualTo(type);
    assertThat(message.path("version").asInt()).isEqualTo(1);
    assertThat(message.path("occurredAt").asText()).isEqualTo(NOW.toString());
    assertThat(message.path("orderId").asText()).isEqualTo(ORDER.toString());
    assertThat(message.path("aggregateVersion").asInt()).isEqualTo(aggregateVersion);
    assertThat(message.path("payload").isObject()).isTrue();
  }
}
