package com.codeja.master_acdc.ordering.infrastructure.adapters.in.messaging;

import static com.codeja.master_acdc.ordering.infrastructure.adapters.in.messaging.OrderSupportJsonFields.deadline;
import static com.codeja.master_acdc.ordering.infrastructure.adapters.in.messaging.OrderSupportJsonFields.integer;
import static com.codeja.master_acdc.ordering.infrastructure.adapters.in.messaging.OrderSupportJsonFields.optionalVocabulary;
import static com.codeja.master_acdc.ordering.infrastructure.adapters.in.messaging.OrderSupportJsonFields.uuid;
import static com.codeja.master_acdc.ordering.infrastructure.adapters.in.messaging.OrderSupportJsonFields.vocabulary;

import com.codeja.master_acdc.ordering.application.OrderProjectionRejectedException;
import com.codeja.master_acdc.ordering.application.port.OrderSupportProjectionEvent;
import java.util.Optional;
import java.util.Set;
import tools.jackson.databind.JsonNode;

/** Valida metadatos operativos antes de que el listener escriba cualquiera de las vistas. */
final class OrderSupportEventMapper {
  private static final Set<String> LIFECYCLE =
      Set.of(
          "OrderPlaced",
          "OrderPaymentStarted",
          "OrderPaymentAbandoned",
          "OrderConfirmed",
          "OrderCancelled",
          "OrderRefunded",
          "OrderRejected");
  private static final Set<String> STEPS =
      Set.of(
          "CHECKOUT_STARTED",
          "STOCK_RESERVED",
          "STOCK_REJECTED",
          "PAYMENT_CAPTURED",
          "PAYMENT_DECLINED",
          "INVENTORY_TIMEOUT",
          "PAYMENT_TIMEOUT",
          "REFUND_STARTED",
          "RELEASE_STARTED",
          "PAYMENT_REFUNDED",
          "STOCK_RELEASED",
          "COMPENSATION_RETRIED",
          "COMPENSATION_STUCK",
          "COMPENSATION_RELAUNCHED");
  private static final Set<String> STATES =
      Set.of(
          "RESERVING_STOCK",
          "CAPTURING_PAYMENT",
          "COMPLETED",
          "REFUNDING_PAYMENT",
          "RELEASING_STOCK",
          "COMPENSATION_STUCK",
          "FAILED");
  private static final Set<String> REASONS =
      Set.of(
          "INSUFFICIENT_STOCK",
          "UNKNOWN_PRODUCT",
          "PAYMENT_DECLINED",
          "INVENTORY_TIMEOUT",
          "PAYMENT_TIMEOUT");
  private static final Set<String> COMPENSATIONS = Set.of("REFUND_PAYMENT", "RELEASE_STOCK");

  private OrderSupportEventMapper() {}

  static Optional<OrderSupportProjectionEvent> toEvent(OrderEventMessage message) {
    if (message.version() != 1) {
      throw reject("version");
    }
    boolean progress = "OrderCheckoutProgressed".equals(message.type());
    if (!progress && !LIFECYCLE.contains(message.type())) {
      return Optional.empty();
    }
    var header = header(message);
    JsonNode payload = message.payload();
    if (payload == null || !payload.isObject()) {
      throw reject("payload");
    }
    Optional<OrderSupportProjectionEvent.Rejection> rejection =
        "OrderRejected".equals(message.type())
            ? Optional.of(
                new OrderSupportProjectionEvent.Rejection(
                    uuid(payload, "sagaId"), vocabulary(payload, "reason", REASONS)))
            : Optional.empty();
    return Optional.of(
        new OrderSupportProjectionEvent(
            header, progress ? Optional.of(progress(payload)) : Optional.empty(), rejection));
  }

  private static OrderSupportProjectionEvent.Header header(OrderEventMessage message) {
    if (message.eventId() == null
        || message.orderId() == null
        || message.occurredAt() == null
        || message.aggregateVersion() < 1) {
      throw reject("envelope");
    }
    return new OrderSupportProjectionEvent.Header(
        message.eventId(),
        message.type(),
        message.orderId(),
        message.aggregateVersion(),
        message.occurredAt());
  }

  private static OrderSupportProjectionEvent.Progress progress(JsonNode payload) {
    String state = vocabulary(payload, "state", STATES);
    var snapshot =
        new OrderSupportProjectionEvent.Snapshot(
            state,
            integer(payload, "retries", 0, 3),
            optionalVocabulary(payload, "reason", REASONS),
            optionalVocabulary(payload, "compensationStep", COMPENSATIONS),
            deadline(payload));
    validateSnapshot(snapshot);
    return new OrderSupportProjectionEvent.Progress(
        uuid(payload, "sagaId"),
        integer(payload, "sagaVersion", 1, Integer.MAX_VALUE),
        integer(payload, "stepIndex", 0, 1),
        vocabulary(payload, "step", STEPS),
        snapshot);
  }

  private static void validateSnapshot(OrderSupportProjectionEvent.Snapshot snapshot) {
    validatePresence(snapshot);
    validateRetries(snapshot);
    validateCompensation(snapshot);
  }

  private static void validatePresence(OrderSupportProjectionEvent.Snapshot snapshot) {
    String state = snapshot.state();
    boolean compensating =
        Set.of("REFUNDING_PAYMENT", "RELEASING_STOCK", "COMPENSATION_STUCK").contains(state);
    boolean waiting =
        Set.of("RESERVING_STOCK", "CAPTURING_PAYMENT", "REFUNDING_PAYMENT", "RELEASING_STOCK")
            .contains(state);
    if (snapshot.reason().isPresent() != (compensating || "FAILED".equals(state))
        || snapshot.compensationStep().isPresent() != compensating
        || snapshot.deadline().isPresent() != waiting) {
      throw reject("checkout-snapshot");
    }
  }

  private static void validateRetries(OrderSupportProjectionEvent.Snapshot snapshot) {
    boolean idle =
        Set.of("RESERVING_STOCK", "CAPTURING_PAYMENT", "COMPLETED", "FAILED")
            .contains(snapshot.state());
    if (("COMPENSATION_STUCK".equals(snapshot.state()) && snapshot.retries() != 3)
        || (idle && snapshot.retries() != 0)) {
      throw reject("retries");
    }
  }

  private static void validateCompensation(OrderSupportProjectionEvent.Snapshot snapshot) {
    String state = snapshot.state();
    if ("REFUNDING_PAYMENT".equals(state)
        && (!snapshot.reason().equals(Optional.of("PAYMENT_TIMEOUT"))
            || !snapshot.compensationStep().equals(Optional.of("REFUND_PAYMENT")))) {
      throw reject("compensationStep");
    }
    if ("RELEASING_STOCK".equals(state)
        && !snapshot.compensationStep().equals(Optional.of("RELEASE_STOCK"))) {
      throw reject("compensationStep");
    }
  }

  private static OrderProjectionRejectedException reject(String field) {
    return new OrderProjectionRejectedException("invalid-support-" + field);
  }
}
