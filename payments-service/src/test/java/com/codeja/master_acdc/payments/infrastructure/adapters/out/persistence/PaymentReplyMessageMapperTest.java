package com.codeja.master_acdc.payments.infrastructure.adapters.out.persistence;

import static org.assertj.core.api.Assertions.assertThat;

import com.codeja.master_acdc.payments.domain.event.PaymentCaptured;
import com.codeja.master_acdc.payments.domain.event.PaymentDeclined;
import com.codeja.master_acdc.payments.domain.event.PaymentEvent;
import com.codeja.master_acdc.payments.domain.event.PaymentRefunded;
import com.codeja.master_acdc.payments.domain.event.PaymentUnavailable;
import com.codeja.master_acdc.payments.domain.model.PaymentUnavailableReason;
import java.io.IOException;
import java.io.InputStream;
import java.time.Instant;
import java.util.UUID;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

class PaymentReplyMessageMapperTest {
  private static final UUID SAGA = UUID.fromString("713be12a-bf25-40d8-9297-309c3f670932");
  private static final Instant OCCURRED_AT = Instant.parse("2026-12-05T10:15:30Z");
  private static final JsonMapper JSON = JsonMapper.builder().build();

  @Test
  @DisplayName("Comandos y respuestas conservan la correlación contractual")
  void should_map_captured_when_event_is_captured() {
    assertEnvelope(
        new PaymentCaptured(SAGA, OCCURRED_AT),
        UUID.fromString("0c5d1f8e-2a4b-4c6d-8e0f-1a2b3c4d5e08"),
        "payment-captured.v1.example.json");
  }

  @Test
  @DisplayName("PaymentDeclined conserva su correlación")
  void should_map_declined_when_event_is_declined() {
    assertEnvelope(
        new PaymentDeclined(SAGA, OCCURRED_AT),
        UUID.fromString("0c5d1f8e-2a4b-4c6d-8e0f-1a2b3c4d5e09"),
        "payment-declined.v1.example.json");
  }

  @Test
  @DisplayName("PaymentRefunded conserva su correlación")
  void should_map_refunded_when_event_is_refunded() {
    assertEnvelope(
        new PaymentRefunded(SAGA, OCCURRED_AT),
        UUID.fromString("0c5d1f8e-2a4b-4c6d-8e0f-1a2b3c4d5e10"),
        "payment-refunded.v1.example.json");
  }

  @Test
  @DisplayName("PaymentUnavailable conserva su motivo")
  void should_map_unavailable_when_event_is_unavailable() {
    assertEnvelope(
        new PaymentUnavailable(
            SAGA, PaymentUnavailableReason.PAYMENT_GATEWAY_UNAVAILABLE, OCCURRED_AT),
        UUID.fromString("0c5d1f8e-2a4b-4c6d-8e0f-1a2b3c4d5e12"),
        "payment-unavailable.v1.example.json");
  }

  @Test
  @DisplayName("Una respuesta nueva conserva la identidad recibida")
  void should_use_the_same_message_when_event_and_identity_repeat() {
    UUID eventId = UUID.fromString("0c5d1f8e-2a4b-4c6d-8e0f-1a2b3c4d5e08");
    PaymentEvent event = new PaymentCaptured(SAGA, OCCURRED_AT);

    assertThat(PaymentReplyMessageMapper.message(event, eventId))
        .isEqualTo(PaymentReplyMessageMapper.message(event, eventId));
  }

  private static void assertEnvelope(PaymentEvent event, UUID eventId, String example) {
    JsonNode expected = resource(example);

    assertThat(PaymentReplyMessageMapper.message(event, eventId)).isEqualTo(expected);
  }

  private static JsonNode resource(String name) {
    try (InputStream stream =
        PaymentReplyMessageMapperTest.class.getResourceAsStream("/api/events/" + name)) {
      if (stream == null) {
        throw new IllegalStateException("Missing test resource /api/events/" + name);
      }
      return JSON.readTree(stream);
    } catch (IOException failure) {
      throw new IllegalStateException("Could not read test resource /api/events/" + name, failure);
    }
  }
}
