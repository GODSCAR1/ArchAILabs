package com.codeja.master_acdc.ordering.infrastructure.adapters.out.persistence;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.codeja.master_acdc.ordering.domain.checkout.CheckoutCommand;
import com.codeja.master_acdc.ordering.domain.checkout.CompensationStep;
import com.codeja.master_acdc.ordering.domain.model.OrderLine;
import java.math.BigDecimal;
import java.time.Instant;
import java.util.Currency;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import tools.jackson.databind.DeserializationFeature;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

class CheckoutCommandMessageMapperTest {
  private static final JsonMapper JSON =
      JsonMapper.builder().enable(DeserializationFeature.USE_BIG_DECIMAL_FOR_FLOATS).build();
  private static final UUID SAGA = UUID.fromString("11111111-1111-1111-1111-111111111111");
  private static final UUID ORDER = UUID.fromString("22222222-2222-2222-2222-222222222222");
  private static final UUID PRODUCT = UUID.fromString("33333333-3333-3333-3333-333333333333");
  private static final UUID EVENT = UUID.fromString("44444444-4444-4444-4444-444444444444");
  private static final Instant AT = Instant.parse("2026-12-05T10:15:30Z");
  private static final Currency EUR = Currency.getInstance("EUR");

  @Test
  @DisplayName("Comandos llegan al participante correcto")
  void should_route_each_command_when_it_is_remote() {
    assertCommand(
        new CheckoutCommand.ReserveStock(SAGA, ORDER, List.of(new OrderLine(PRODUCT, 2))),
        "inventory.checkout-commands",
        "ReserveStock");
    assertCommand(
        new CheckoutCommand.ReleaseStock(SAGA, ORDER),
        "inventory.checkout-commands",
        "ReleaseStock");
    assertCommand(
        new CheckoutCommand.CapturePayment(SAGA, ORDER, new BigDecimal("25.30"), EUR),
        "payments.checkout-commands",
        "CapturePayment");
    assertCommand(
        new CheckoutCommand.RefundPayment(SAGA, ORDER),
        "payments.checkout-commands",
        "RefundPayment");
    assertCommand(
        new CheckoutCommand.IssueInvoice(SAGA, ORDER, new BigDecimal("25.30"), EUR),
        "billing.checkout-commands",
        "IssueInvoice");
  }

  @Test
  @DisplayName("Comando de factura lleva el importe fijado y nada personal")
  void should_write_exact_amount_without_personal_data_when_issuing_invoice() {
    JsonNode message =
        message(new CheckoutCommand.IssueInvoice(SAGA, ORDER, new BigDecimal("200.00"), EUR));

    assertThat(message.path("payload").path("total").decimalValue()).isEqualByComparingTo("200.00");
    assertThat(message.path("payload").path("currency").asText()).isEqualTo("EUR");
    assertThat(message.has("customerId")).isFalse();
    assertThat(message.path("payload").has("customerName")).isFalse();
  }

  @Test
  @DisplayName("Reserva lleva sus líneas y nada personal")
  void should_write_lines_without_personal_data_when_reserving() {
    JsonNode message =
        message(new CheckoutCommand.ReserveStock(SAGA, ORDER, List.of(new OrderLine(PRODUCT, 2))));

    JsonNode line = message.path("payload").path("lines").get(0);
    assertThat(line.path("productId").asText()).isEqualTo(PRODUCT.toString());
    assertThat(line.path("quantity").asInt()).isEqualTo(2);
    assertThat(line.has("productName")).isFalse();
    assertThat(line.has("customerName")).isFalse();
    assertThat(message.has("customerId")).isFalse();
  }

  @ParameterizedTest
  @ValueSource(strings = {"0", "25.3000", "99999999999999999.99"})
  void should_conserve_exact_amount_when_capturing(String total) {
    JsonNode message = message(capture(new BigDecimal(total)));

    assertThat(message.path("payload").path("total").decimalValue()).isEqualByComparingTo(total);
    assertThat(message.path("payload").path("currency").asText()).isEqualTo("EUR");
  }

  @ParameterizedTest
  @ValueSource(strings = {"-1", "100000000000000000", "25.301"})
  void should_reject_capture_when_amount_is_outside_contract(String total) {
    assertThatThrownBy(() -> message(capture(new BigDecimal(total))))
        .isInstanceOf(IllegalArgumentException.class);
  }

  @Test
  void should_reject_local_commands_when_enqueuing() {
    assertThatThrownBy(() -> message(new CheckoutCommand.ConfirmOrder(SAGA, ORDER)))
        .isInstanceOf(IllegalArgumentException.class);
    assertThatThrownBy(
            () ->
                message(
                    new CheckoutCommand.RejectOrder(
                        SAGA,
                        ORDER,
                        com.codeja.master_acdc.ordering.domain.checkout.CheckoutFailureReason
                            .INSUFFICIENT_STOCK)))
        .isInstanceOf(IllegalArgumentException.class);
    assertThatThrownBy(
            () ->
                message(
                    new CheckoutCommand.AlertCompensationStuck(
                        SAGA, CompensationStep.RELEASE_STOCK)))
        .isInstanceOf(IllegalArgumentException.class);
    assertThatThrownBy(() -> message(new CheckoutCommand.WarnInvoiceRetry(SAGA, ORDER)))
        .isInstanceOf(IllegalArgumentException.class);
  }

  private static CheckoutCommand capture(BigDecimal total) {
    return new CheckoutCommand.CapturePayment(SAGA, ORDER, total, EUR);
  }

  private static void assertCommand(CheckoutCommand command, String topic, String type) {
    CheckoutCommandMessage routed = CheckoutCommandMessageMapper.toMessage(EVENT, AT, command);
    assertThat(routed.topic()).isEqualTo(topic);
    JsonNode message = JSON.readTree(routed.message());
    assertThat(message.path("eventId").asText()).isEqualTo(EVENT.toString());
    assertThat(message.path("type").asText()).isEqualTo(type);
    assertThat(message.path("version").asInt()).isEqualTo(1);
    assertThat(message.path("occurredAt").asText()).isEqualTo(AT.toString());
    assertThat(message.path("sagaId").asText()).isEqualTo(SAGA.toString());
    assertThat(message.path("orderId").asText()).isEqualTo(ORDER.toString());
    assertThat(message.path("payload").isObject()).isTrue();
  }

  private static JsonNode message(CheckoutCommand command) {
    CheckoutCommandMessage routed = CheckoutCommandMessageMapper.toMessage(EVENT, AT, command);
    return JSON.readTree(routed.message());
  }
}
