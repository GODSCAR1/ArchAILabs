package com.codeja.master_acdc.ordering.infrastructure.adapters.in.messaging;

import com.codeja.master_acdc.ordering.application.OrderProjectionRejectedException;
import com.codeja.master_acdc.ordering.application.port.OrderProjectionEvent;
import com.codeja.master_acdc.ordering.domain.model.OrderStatus;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.json.JsonMapper;

/** Traduce el contrato de integración a la entrada de los proyectores (docs/events.md). */
final class OrderProjectionEventMapper {
  private static final int SUPPORTED_VERSION = 1;
  private static final int CREATION_VERSION = 1;
  private static final int MIN_TRANSITION_VERSION = 2;
  private static final JsonMapper JSON = JsonMapper.builder().build();

  private OrderProjectionEventMapper() {}

  static Optional<OrderProjectionEvent> toEvent(OrderEventMessage message) {
    requireSupportedVersion(message);
    return switch (message.type()) {
      case "OrderPlaced" -> Optional.of(placed(message));
      case "OrderPaymentStarted" ->
          Optional.of(transition(message, "order.payment-started.v1", OrderStatus.PAYING));
      case "OrderPaymentAbandoned" ->
          Optional.of(transition(message, "order.payment-abandoned.v1", OrderStatus.PENDING));
      case "OrderConfirmed" -> Optional.of(confirmed(message));
      case "OrderCancelled" ->
          Optional.of(transition(message, "order.cancelled.v1", OrderStatus.CANCELLED));
      case "OrderRefunded" ->
          Optional.of(transition(message, "order.refunded.v1", OrderStatus.REFUNDED));
      case "OrderRejected" ->
          Optional.of(transition(message, "order.rejected.v1", OrderStatus.REJECTED));
      default -> Optional.empty();
    };
  }

  private static void requireSupportedVersion(OrderEventMessage message) {
    boolean supportedProgress =
        "OrderCheckoutProgressed".equals(message.type()) && message.version() == 2;
    if (message.version() != SUPPORTED_VERSION && !supportedProgress) {
      throw new OrderProjectionRejectedException("unsupported-contract-version");
    }
  }

  private static OrderProjectionEvent placed(OrderEventMessage message) {
    OrderEventMessage.Payload payload = requirePayload(message);
    UUID customerId = payload.customerId();
    Instant placedAt = payload.placedAt();
    if (message.aggregateVersion() != CREATION_VERSION
        || customerId == null
        || placedAt == null
        || !message.occurredAt().equals(placedAt)) {
      throw new OrderProjectionRejectedException("invalid-placed-snapshot");
    }
    List<OrderProjectionEvent.Line> lines = lines(payload.lines());
    var snapshot =
        new OrderProjectionEvent.Snapshot(
            customerId, payload.customerName(), placedAt, lines, false);
    return new OrderProjectionEvent(
        header(message, "order.placed.v1"),
        OrderStatus.PENDING,
        Optional.of(snapshot),
        Optional.empty());
  }

  private static OrderProjectionEvent confirmed(OrderEventMessage message) {
    OrderEventMessage.Payload payload = requirePayload(message);
    Optional<String> fixedAmount =
        Optional.ofNullable(payload.fixedAmount()).map(amount -> amount.toPlainString());
    return transition(message, "order.confirmed.v1", OrderStatus.PAID, fixedAmount);
  }

  private static OrderProjectionEvent transition(
      OrderEventMessage message, String internalType, OrderStatus status) {
    return transition(message, internalType, status, Optional.empty());
  }

  private static OrderProjectionEvent transition(
      OrderEventMessage message,
      String internalType,
      OrderStatus status,
      Optional<String> fixedAmount) {
    requirePayload(message);
    if (message.aggregateVersion() < MIN_TRANSITION_VERSION) {
      throw new OrderProjectionRejectedException("invalid-transition-version");
    }
    return new OrderProjectionEvent(
        header(message, internalType), status, Optional.empty(), fixedAmount);
  }

  private static List<OrderProjectionEvent.Line> lines(List<OrderEventMessage.Line> lines) {
    if (lines == null || lines.isEmpty()) {
      throw new OrderProjectionRejectedException("invalid-placed-snapshot");
    }
    var products = new HashSet<UUID>();
    var mapped = new ArrayList<OrderProjectionEvent.Line>();
    for (OrderEventMessage.Line line : lines) {
      if (!products.add(line.productId())) {
        throw new OrderProjectionRejectedException("duplicate-snapshot-product");
      }
      mapped.add(
          new OrderProjectionEvent.Line(line.productId(), line.quantity(), line.productName()));
    }
    return mapped;
  }

  private static OrderProjectionEvent.Header header(
      OrderEventMessage message, String internalType) {
    return new OrderProjectionEvent.Header(
        internalType, message.orderId(), message.aggregateVersion(), message.occurredAt());
  }

  private static OrderEventMessage.Payload requirePayload(OrderEventMessage message) {
    var payload = message.payload();
    if (payload == null || payload.isNull()) {
      throw new OrderProjectionRejectedException("missing-event-payload");
    }
    try {
      return JSON.treeToValue(payload, OrderEventMessage.Payload.class);
    } catch (JacksonException invalid) {
      throw new OrderProjectionRejectedException("invalid-event-payload", invalid);
    }
  }
}
