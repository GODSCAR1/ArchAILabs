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
  private static final Set<String> V1_STEPS =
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
  private static final Set<String> V1_STATES =
      Set.of(
          "RESERVING_STOCK",
          "CAPTURING_PAYMENT",
          "COMPLETED",
          "REFUNDING_PAYMENT",
          "RELEASING_STOCK",
          "COMPENSATION_STUCK",
          "FAILED");
  private static final Set<String> INVOICE_STEPS =
      Set.of("INVOICE_REQUESTED", "INVOICE_RETRY_WARNING", "INVOICE_ISSUED");
  private static final Set<String> INVOICE_STATES = Set.of("ISSUING_INVOICE");
  private static final Set<String> V2_STEPS = union(V1_STEPS, INVOICE_STEPS);
  private static final Set<String> V2_STATES = union(V1_STATES, INVOICE_STATES);
  private static final Set<String> REASONS =
      Set.of(
          "INSUFFICIENT_STOCK",
          "UNKNOWN_PRODUCT",
          "PAYMENT_DECLINED",
          "INVENTORY_TIMEOUT",
          "PAYMENT_TIMEOUT",
          "PAYMENT_GATEWAY_UNAVAILABLE",
          "PAYMENT_CAPACITY_EXCEEDED");
  private static final Set<String> COMPENSATIONS = Set.of("REFUND_PAYMENT", "RELEASE_STOCK");

  private OrderSupportEventMapper() {}

  private static Set<String> union(Set<String> left, Set<String> right) {
    Set<String> union = new java.util.HashSet<>(left);
    union.addAll(right);
    return union;
  }

  static Optional<OrderSupportProjectionEvent> toEvent(OrderEventMessage message) {
    boolean progress = "OrderCheckoutProgressed".equals(message.type());
    int version = supportedVersion(message, progress);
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
            header,
            progress ? Optional.of(progress(payload, version)) : Optional.empty(),
            rejection));
  }

  private static int supportedVersion(OrderEventMessage message, boolean progress) {
    if (message.version() == 1) {
      return 1;
    }
    if (progress && message.version() == 2) {
      return 2;
    }
    throw reject("version");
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

  private static OrderSupportProjectionEvent.Progress progress(JsonNode payload, int version) {
    String step = vocabulary(payload, "step", version == 2 ? V2_STEPS : V1_STEPS);
    String state = vocabulary(payload, "state", version == 2 ? V2_STATES : V1_STATES);
    var snapshot =
        new OrderSupportProjectionEvent.Snapshot(
            state,
            integer(payload, "retries", 0, version == 2 ? Integer.MAX_VALUE : 3),
            optionalVocabulary(payload, "reason", REASONS),
            optionalVocabulary(payload, "compensationStep", COMPENSATIONS),
            deadline(payload));
    validateSnapshot(snapshot, version, step);
    return new OrderSupportProjectionEvent.Progress(
        uuid(payload, "sagaId"),
        integer(payload, "sagaVersion", 1, Integer.MAX_VALUE),
        integer(payload, "stepIndex", 0, 1),
        step,
        snapshot);
  }

  private static void validateSnapshot(
      OrderSupportProjectionEvent.Snapshot snapshot, int version, String step) {
    validatePresence(snapshot);
    if (version == 2) {
      validateInvoice(snapshot, step);
    }
    validateRetries(snapshot, version, step);
    validateCompensation(snapshot);
  }

  private static void validatePresence(OrderSupportProjectionEvent.Snapshot snapshot) {
    String state = snapshot.state();
    boolean compensating =
        Set.of("REFUNDING_PAYMENT", "RELEASING_STOCK", "COMPENSATION_STUCK").contains(state);
    boolean waiting =
        Set.of(
                "RESERVING_STOCK",
                "CAPTURING_PAYMENT",
                "REFUNDING_PAYMENT",
                "RELEASING_STOCK",
                "ISSUING_INVOICE")
            .contains(state);
    if (snapshot.reason().isPresent() != (compensating || "FAILED".equals(state))
        || snapshot.compensationStep().isPresent() != compensating
        || snapshot.deadline().isPresent() != waiting) {
      throw reject("checkout-snapshot");
    }
  }

  private static void validateInvoice(OrderSupportProjectionEvent.Snapshot snapshot, String step) {
    String state = snapshot.state();
    if ("ISSUING_INVOICE".equals(state)
        && !Set.of("PAYMENT_CAPTURED", "INVOICE_REQUESTED", "INVOICE_RETRY_WARNING")
            .contains(step)) {
      throw reject("checkout-invoice-step");
    }
    if (INVOICE_STEPS.contains(step)
        && !"INVOICE_ISSUED".equals(step)
        && !"ISSUING_INVOICE".equals(state)) {
      throw reject("checkout-invoice-state");
    }
    if ("INVOICE_ISSUED".equals(step) && !"COMPLETED".equals(state)) {
      throw reject("checkout-invoice-state");
    }
  }

  private static void validateRetries(
      OrderSupportProjectionEvent.Snapshot snapshot, int version, String step) {
    String state = snapshot.state();
    if ("COMPENSATION_STUCK".equals(state) && snapshot.retries() != 3) {
      throw reject("retries");
    }
    boolean idle = Set.of("RESERVING_STOCK", "CAPTURING_PAYMENT", "FAILED").contains(state);
    if (idle && snapshot.retries() != 0) {
      throw reject("retries");
    }
    if (version == 1 && "COMPLETED".equals(state) && snapshot.retries() != 0) {
      throw reject("retries");
    }
    if (version == 2) {
      validateInvoiceRetries(snapshot, step);
    }
  }

  private static void validateInvoiceRetries(
      OrderSupportProjectionEvent.Snapshot snapshot, String step) {
    validateCompensationRetries(snapshot);
    validateIssuingRetries(snapshot, step);
    validateCompletedRetries(snapshot, step);
  }

  private static void validateCompensationRetries(OrderSupportProjectionEvent.Snapshot snapshot) {
    boolean compensating =
        Set.of("REFUNDING_PAYMENT", "RELEASING_STOCK").contains(snapshot.state());
    if (compensating && snapshot.retries() > 3) {
      throw reject("retries");
    }
  }

  private static void validateIssuingRetries(
      OrderSupportProjectionEvent.Snapshot snapshot, String step) {
    if (!"ISSUING_INVOICE".equals(snapshot.state())) {
      return;
    }
    boolean zero = "PAYMENT_CAPTURED".equals(step) || "INVOICE_REQUESTED".equals(step);
    boolean warning = "INVOICE_RETRY_WARNING".equals(step) && snapshot.retries() != 3;
    if ((zero && snapshot.retries() != 0) || warning) {
      throw reject("retries");
    }
  }

  private static void validateCompletedRetries(
      OrderSupportProjectionEvent.Snapshot snapshot, String step) {
    boolean completed = "COMPLETED".equals(snapshot.state());
    if (completed && !"INVOICE_ISSUED".equals(step) && snapshot.retries() != 0) {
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
