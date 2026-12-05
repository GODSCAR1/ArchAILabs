package com.codeja.master_acdc.payments;

import java.util.UUID;

/** Envoltorios v1 reales para los IT; los ejemplos canónicos viven en api/events sin tocarse. */
final class PaymentCheckoutFixtures {
  private static final String OCCURRED_AT = "2031-04-01T10:00:00Z";

  private PaymentCheckoutFixtures() {}

  static String capture(UUID sagaId, UUID orderId, String total, String currency) {
    return capture(UUID.randomUUID(), sagaId, orderId, total, currency);
  }

  static String capture(UUID eventId, UUID sagaId, UUID orderId, String total, String currency) {
    return """
    {
      "eventId": "%s",
      "type": "CapturePayment",
      "version": 1,
      "occurredAt": "%s",
      "sagaId": "%s",
      "orderId": "%s",
      "payload": {
        "total": %s,
        "currency": "%s"
      }
    }
    """
        .formatted(eventId, OCCURRED_AT, sagaId, orderId, total, currency);
  }

  static String refund(UUID sagaId, UUID orderId) {
    return refund(UUID.randomUUID(), sagaId, orderId);
  }

  static String refund(UUID eventId, UUID sagaId, UUID orderId) {
    return """
    {
      "eventId": "%s",
      "type": "RefundPayment",
      "version": 1,
      "occurredAt": "%s",
      "sagaId": "%s",
      "orderId": "%s",
      "payload": {}
    }
    """
        .formatted(eventId, OCCURRED_AT, sagaId, orderId);
  }

  static String reply(UUID eventId, String type, UUID sagaId) {
    return """
    {
      "eventId": "%s",
      "type": "%s",
      "version": 1,
      "occurredAt": "%s",
      "sagaId": "%s",
      "payload": {}
    }
    """
        .formatted(eventId, type, OCCURRED_AT, sagaId);
  }
}
