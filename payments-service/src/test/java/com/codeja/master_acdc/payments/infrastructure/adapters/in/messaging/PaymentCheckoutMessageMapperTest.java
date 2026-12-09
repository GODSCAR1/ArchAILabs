package com.codeja.master_acdc.payments.infrastructure.adapters.in.messaging;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.codeja.master_acdc.payments.domain.model.Payment;
import java.io.IOException;
import java.io.InputStream;
import java.math.BigDecimal;
import java.util.UUID;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.DeserializationFeature;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ObjectNode;

class PaymentCheckoutMessageMapperTest {
  private static final String SAGA = "713be12a-bf25-40d8-9297-309c3f670932";
  private static final String ORDER = "1f0a0fbb-2f6a-4b6e-9b42-6f6c2b8f5c11";
  private static final JsonMapper JSON =
      JsonMapper.builder().enable(DeserializationFeature.USE_BIG_DECIMAL_FOR_FLOATS).build();

  @Test
  @DisplayName("Comandos y respuestas conservan la correlación contractual")
  void should_parse_capture_when_example_is_canonical() {
    PaymentCheckoutCommand command = PaymentCheckoutMessageMapper.from(capture(), SAGA);

    assertThat(command.type()).isEqualTo(PaymentCheckoutType.CAPTURE_PAYMENT);
    assertThat(command.sagaId()).isEqualTo(UUID.fromString(SAGA));
    assertThat(command.orderId()).isEqualTo(UUID.fromString(ORDER));
    assertThat(command.total()).isEqualByComparingTo(new BigDecimal("25.30"));
    assertThat(command.currency()).isEqualTo("EUR");
  }

  @Test
  @DisplayName("Un comando de anulación no lleva importe")
  void should_parse_refund_without_amount_when_example_is_canonical() {
    PaymentCheckoutCommand command = PaymentCheckoutMessageMapper.from(refund(), SAGA);

    assertThat(command.type()).isEqualTo(PaymentCheckoutType.REFUND_PAYMENT);
    assertThat(command.total()).isNull();
    assertThat(command.currency()).isNull();
  }

  @Test
  @DisplayName("La captura acepta cero y el máximo contractual")
  void should_keep_exact_decimal_when_total_is_the_contractual_maximum() {
    PaymentCheckoutCommand maximum =
        PaymentCheckoutMessageMapper.from(captureWithTotal("99999999999999999.99"), SAGA);
    PaymentCheckoutCommand zero = PaymentCheckoutMessageMapper.from(captureWithTotal("0"), SAGA);

    assertThat(maximum.total()).isEqualByComparingTo(Payment.MAX_TOTAL);
    assertThat(maximum.total().toPlainString()).isEqualTo("99999999999999999.99");
    assertThat(zero.total()).isEqualByComparingTo(BigDecimal.ZERO);
  }

  @Test
  @DisplayName("La escala decimal no se trunca al leer el JSON")
  void should_keep_scale_when_total_has_trailing_zeros() {
    PaymentCheckoutCommand command =
        PaymentCheckoutMessageMapper.from(captureWithTotal("1.2300"), SAGA);

    assertThat(command.total().toPlainString()).isEqualTo("1.2300");
    assertThat(command.total()).isEqualByComparingTo(new BigDecimal("1.23"));
  }

  @Test
  @DisplayName("Campos adicionales no impiden procesar un comando válido")
  void should_accept_additional_fields_when_envelope_and_payload_carry_them() {
    ObjectNode command = capture();
    command.put("extra", "value");
    ((ObjectNode) command.path("payload")).put("note", "ignored");

    PaymentCheckoutCommand parsed = PaymentCheckoutMessageMapper.from(command, SAGA);

    assertThat(parsed.sagaId()).isEqualTo(UUID.fromString(SAGA));
  }

  @Test
  @DisplayName("Un UUID en mayúsculas es conforme al formato contractual")
  void should_accept_uppercase_uuid_when_format_is_contractual() {
    ObjectNode command = capture();
    command.put("sagaId", SAGA.toUpperCase());
    command.put("orderId", ORDER.toUpperCase());

    PaymentCheckoutCommand parsed = PaymentCheckoutMessageMapper.from(command, SAGA.toUpperCase());

    assertThat(parsed.sagaId()).isEqualTo(UUID.fromString(SAGA));
    assertThat(parsed.orderId()).isEqualTo(UUID.fromString(ORDER));
  }

  @Test
  @DisplayName("La clave debe existir y coincidir con sagaId")
  void should_reject_when_key_is_missing_or_differs() {
    assertThatThrownBy(() -> PaymentCheckoutMessageMapper.from(capture(), null))
        .isInstanceOf(PaymentCheckoutCommandRejectedException.class);
    assertThatThrownBy(
            () ->
                PaymentCheckoutMessageMapper.from(
                    capture(), "0c5d1f8e-2a4b-4c6d-8e0f-1a2b3c4d5e03"))
        .isInstanceOf(PaymentCheckoutCommandRejectedException.class);
    assertThatThrownBy(() -> PaymentCheckoutMessageMapper.from(capture(), "not-a-uuid"))
        .isInstanceOf(PaymentCheckoutCommandRejectedException.class);
  }

  @Test
  @DisplayName("Tipo o versión no admitidos son veneno")
  void should_reject_when_type_or_version_is_invalid() {
    ObjectNode wrongType = capture();
    wrongType.put("type", "CapturePaymentV2");
    ObjectNode wrongVersion = capture();
    wrongVersion.put("version", 2);
    ObjectNode decimalVersion = capture();
    decimalVersion.put("version", 1.0);
    ObjectNode stringVersion = capture();
    stringVersion.put("version", "1");

    assertThatThrownBy(() -> PaymentCheckoutMessageMapper.from(wrongType, SAGA))
        .isInstanceOf(PaymentCheckoutCommandRejectedException.class);
    assertThatThrownBy(() -> PaymentCheckoutMessageMapper.from(wrongVersion, SAGA))
        .isInstanceOf(PaymentCheckoutCommandRejectedException.class);
    assertThatThrownBy(() -> PaymentCheckoutMessageMapper.from(decimalVersion, SAGA))
        .isInstanceOf(PaymentCheckoutCommandRejectedException.class);
    assertThatThrownBy(() -> PaymentCheckoutMessageMapper.from(stringVersion, SAGA))
        .isInstanceOf(PaymentCheckoutCommandRejectedException.class);
  }

  @Test
  @DisplayName("Los campos requeridos no pueden faltar ni ser nulos")
  void should_reject_when_required_field_is_missing_or_null() {
    for (String field : new String[] {"eventId", "sagaId", "orderId", "payload", "occurredAt"}) {
      ObjectNode missing = capture();
      missing.remove(field);
      assertThatThrownBy(() -> PaymentCheckoutMessageMapper.from(missing, SAGA))
          .as("missing %s", field)
          .isInstanceOf(PaymentCheckoutCommandRejectedException.class);

      ObjectNode nullValue = capture();
      nullValue.putNull(field);
      assertThatThrownBy(() -> PaymentCheckoutMessageMapper.from(nullValue, SAGA))
          .as("null %s", field)
          .isInstanceOf(PaymentCheckoutCommandRejectedException.class);
    }
  }

  @Test
  @DisplayName("La captura exige total y moneda válidos")
  void should_reject_when_capture_payload_is_invalid() {
    assertThatThrownBy(() -> PaymentCheckoutMessageMapper.from(captureWithTotal("\"25.30\""), SAGA))
        .isInstanceOf(PaymentCheckoutCommandRejectedException.class);
    assertThatThrownBy(() -> PaymentCheckoutMessageMapper.from(captureWithTotal("1.001"), SAGA))
        .isInstanceOf(PaymentCheckoutCommandRejectedException.class);
    assertThatThrownBy(() -> PaymentCheckoutMessageMapper.from(captureWithTotal("-0.01"), SAGA))
        .isInstanceOf(PaymentCheckoutCommandRejectedException.class);
    assertThatThrownBy(
            () ->
                PaymentCheckoutMessageMapper.from(captureWithTotal("100000000000000000.00"), SAGA))
        .isInstanceOf(PaymentCheckoutCommandRejectedException.class);

    ObjectNode missingTotal = capture();
    ((ObjectNode) missingTotal.path("payload")).remove("total");
    ObjectNode missingCurrency = capture();
    ((ObjectNode) missingCurrency.path("payload")).remove("currency");
    ObjectNode badCurrency = capture();
    ((ObjectNode) badCurrency.path("payload")).put("currency", "eur");

    assertThatThrownBy(() -> PaymentCheckoutMessageMapper.from(missingTotal, SAGA))
        .isInstanceOf(PaymentCheckoutCommandRejectedException.class);
    assertThatThrownBy(() -> PaymentCheckoutMessageMapper.from(missingCurrency, SAGA))
        .isInstanceOf(PaymentCheckoutCommandRejectedException.class);
    assertThatThrownBy(() -> PaymentCheckoutMessageMapper.from(badCurrency, SAGA))
        .isInstanceOf(PaymentCheckoutCommandRejectedException.class);
  }

  @Test
  @DisplayName("La fecha debe llevar zona")
  void should_reject_when_occurred_at_has_no_zone() {
    ObjectNode command = capture();
    command.put("occurredAt", "2026-12-05T10:15:30");

    assertThatThrownBy(() -> PaymentCheckoutMessageMapper.from(command, SAGA))
        .isInstanceOf(PaymentCheckoutCommandRejectedException.class);
  }

  private static ObjectNode captureWithTotal(String total) {
    return (ObjectNode)
        JSON.readTree(
            """
            {
              "eventId": "0c5d1f8e-2a4b-4c6d-8e0f-1a2b3c4d5e03",
              "type": "CapturePayment",
              "version": 1,
              "occurredAt": "2026-12-05T10:15:30Z",
              "sagaId": "713be12a-bf25-40d8-9297-309c3f670932",
              "orderId": "1f0a0fbb-2f6a-4b6e-9b42-6f6c2b8f5c11",
              "payload": {
                "total": %s,
                "currency": "EUR"
              }
            }
            """
                .formatted(total));
  }

  private static ObjectNode capture() {
    return resource("capture-payment.v1.example.json");
  }

  private static ObjectNode refund() {
    return resource("refund-payment.v1.example.json");
  }

  private static ObjectNode resource(String name) {
    try (InputStream stream =
        PaymentCheckoutMessageMapperTest.class.getResourceAsStream("/api/events/" + name)) {
      if (stream == null) {
        throw new IllegalStateException("Missing test resource /api/events/" + name);
      }
      return (ObjectNode) JSON.readTree(stream);
    } catch (IOException failure) {
      throw new IllegalStateException("Could not read test resource /api/events/" + name, failure);
    }
  }
}
