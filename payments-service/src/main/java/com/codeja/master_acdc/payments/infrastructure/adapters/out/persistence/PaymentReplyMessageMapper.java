package com.codeja.master_acdc.payments.infrastructure.adapters.out.persistence;

import com.codeja.master_acdc.payments.domain.event.PaymentCaptured;
import com.codeja.master_acdc.payments.domain.event.PaymentDeclined;
import com.codeja.master_acdc.payments.domain.event.PaymentEvent;
import com.codeja.master_acdc.payments.domain.event.PaymentRefunded;
import com.codeja.master_acdc.payments.domain.event.PaymentUnavailable;
import java.util.UUID;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ObjectNode;

/** Traduce cada respuesta del pago al sobre v1 de {@code ordering.checkout-replies}. */
final class PaymentReplyMessageMapper {
  private static final JsonMapper JSON = JsonMapper.builder().build();

  private PaymentReplyMessageMapper() {}

  static ObjectNode message(PaymentEvent event, UUID eventId) {
    String type =
        switch (event) {
          case PaymentCaptured ignored -> "PaymentCaptured";
          case PaymentDeclined ignored -> "PaymentDeclined";
          case PaymentRefunded ignored -> "PaymentRefunded";
          case PaymentUnavailable ignored -> "PaymentUnavailable";
        };
    ObjectNode message =
        JSON.createObjectNode()
            .put("eventId", eventId.toString())
            .put("type", type)
            .put("version", 1)
            .put("occurredAt", event.occurredAt().toString())
            .put("sagaId", event.sagaId().toString());
    ObjectNode payload = message.putObject("payload");
    if (event instanceof PaymentUnavailable unavailable) {
      payload.put("reason", unavailable.reason().name());
    }
    return message;
  }
}
