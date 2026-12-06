package com.codeja.master_acdc.ordering.infrastructure.adapters.out.events;

import com.codeja.master_acdc.ordering.domain.event.OrderCancelled;
import com.codeja.master_acdc.ordering.domain.event.OrderConfirmed;
import com.codeja.master_acdc.ordering.domain.event.OrderEvent;
import com.codeja.master_acdc.ordering.domain.event.OrderPaymentAbandoned;
import com.codeja.master_acdc.ordering.domain.event.OrderPaymentStarted;
import com.codeja.master_acdc.ordering.domain.event.OrderPlaced;
import com.codeja.master_acdc.ordering.domain.event.OrderRefunded;
import com.codeja.master_acdc.ordering.domain.event.OrderRejected;
import com.codeja.master_acdc.ordering.domain.model.OrderConfirmation;
import com.codeja.master_acdc.ordering.domain.model.OrderLine;
import com.codeja.master_acdc.ordering.domain.model.OrderStatus;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import org.jspecify.annotations.Nullable;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ArrayNode;
import tools.jackson.databind.node.ObjectNode;

/** Traduce cada evento de dominio al sobre de integración de {@code api/events/}. */
final class OrderIntegrationEventMapper {
  private static final JsonMapper JSON = JsonMapper.builder().build();

  private OrderIntegrationEventMapper() {}

  static @Nullable ObjectNode message(OrderEvent event, UUID eventId) {
    return switch (event) {
      case OrderPlaced placed -> placed(placed, eventId);
      case OrderPaymentStarted started ->
          transition(
              header(
                  eventId,
                  "OrderPaymentStarted",
                  started.orderId(),
                  started.aggregateVersion(),
                  started.occurredAt()),
              OrderStatus.PENDING,
              OrderStatus.PAYING);
      case OrderPaymentAbandoned abandoned ->
          transition(
              header(
                  eventId,
                  "OrderPaymentAbandoned",
                  abandoned.orderId(),
                  abandoned.aggregateVersion(),
                  abandoned.occurredAt()),
              OrderStatus.PAYING,
              OrderStatus.PENDING);
      case OrderConfirmed confirmed -> confirmed(confirmed, eventId);
      case OrderCancelled cancelled -> cancelled(cancelled, eventId);
      case OrderRejected rejected -> rejected(rejected, eventId);
      case OrderRefunded refunded -> refunded(refunded, eventId);
    };
  }

  private static ObjectNode placed(OrderPlaced event, UUID eventId) {
    var creation = event.creation();
    ObjectNode payload =
        JSON.createObjectNode()
            .put("customerId", event.customerId().toString())
            .put("customerName", creation.customerName())
            .put("placedAt", creation.placedAt().toString());
    ArrayNode lines = payload.putArray("lines");
    event
        .lines()
        .forEach(
            line ->
                lines
                    .addObject()
                    .put("productId", line.productId().toString())
                    .put("quantity", line.quantity())
                    .put("productName", creation.productNames().get(line.productId())));
    return envelope(
        header(
            eventId, "OrderPlaced", event.orderId(), event.aggregateVersion(), creation.placedAt()),
        payload);
  }

  private static ObjectNode confirmed(OrderConfirmed event, UUID eventId) {
    OrderConfirmation confirmation = event.confirmation();
    if (confirmation == null) {
      throw new IllegalArgumentException("OrderConfirmed requires its fixed amount");
    }
    ObjectNode payload =
        transitionPayload(confirmation.fromStatus(), OrderStatus.PAID, event.lines())
            .put("fixedAmount", confirmation.amount());
    return envelope(
        header(
            eventId,
            "OrderConfirmed",
            event.orderId(),
            requireVersion(event.aggregateVersion()),
            requireTime(event.occurredAt())),
        payload);
  }

  private static ObjectNode rejected(OrderRejected event, UUID eventId) {
    ObjectNode payload =
        transitionPayload(OrderStatus.PENDING, OrderStatus.REJECTED, event.lines())
            .put("sagaId", event.rejection().sagaId().toString())
            .put("reason", event.rejection().reason().name());
    return envelope(
        header(
            eventId,
            "OrderRejected",
            event.orderId(),
            event.aggregateVersion(),
            event.occurredAt()),
        payload);
  }

  private static ObjectNode cancelled(OrderCancelled event, UUID eventId) {
    OrderStatus from = event.fromStatus();
    if (from == null) {
      throw new IllegalArgumentException("New cancellations require their previous status");
    }
    return envelope(
        header(
            eventId,
            "OrderCancelled",
            event.orderId(),
            requireVersion(event.aggregateVersion()),
            requireTime(event.occurredAt())),
        transitionPayload(from, OrderStatus.CANCELLED, event.lines()));
  }

  private static ObjectNode refunded(OrderRefunded event, UUID eventId) {
    if (event.lines().isEmpty()) {
      throw new IllegalArgumentException("OrderRefunded requires its lines");
    }
    return envelope(
        header(
            eventId,
            "OrderRefunded",
            event.orderId(),
            event.aggregateVersion(),
            event.occurredAt()),
        transitionPayload(event.fromStatus(), OrderStatus.REFUNDED, event.lines()));
  }

  private static ObjectNode transition(Envelope envelope, OrderStatus from, OrderStatus to) {
    ObjectNode payload =
        JSON.createObjectNode().put("fromStatus", from.name()).put("toStatus", to.name());
    return envelope(envelope, payload);
  }

  private static ObjectNode transitionPayload(
      OrderStatus from, OrderStatus to, List<OrderLine> lines) {
    ObjectNode payload =
        JSON.createObjectNode().put("fromStatus", from.name()).put("toStatus", to.name());
    ArrayNode payloadLines = payload.putArray("lines");
    lines.forEach(
        line ->
            payloadLines
                .addObject()
                .put("productId", line.productId().toString())
                .put("quantity", line.quantity()));
    return payload;
  }

  private static Envelope header(
      UUID eventId, String type, UUID orderId, int aggregateVersion, Instant occurredAt) {
    return new Envelope(eventId, type, orderId, aggregateVersion, occurredAt);
  }

  private static ObjectNode envelope(Envelope header, ObjectNode payload) {
    ObjectNode envelope = JSON.createObjectNode();
    envelope.put("eventId", header.eventId().toString());
    envelope.put("type", header.type());
    envelope.put("version", 1);
    envelope.put("occurredAt", header.occurredAt().toString());
    envelope.put("orderId", header.orderId().toString());
    envelope.put("aggregateVersion", header.aggregateVersion());
    envelope.set("payload", payload);
    return envelope;
  }

  private static int requireVersion(@Nullable Integer version) {
    if (version == null || version < 1) {
      throw new IllegalArgumentException("New order events require a version");
    }
    return version;
  }

  private static Instant requireTime(@Nullable Instant occurredAt) {
    if (occurredAt == null) {
      throw new IllegalArgumentException("New order events require an occurrence time");
    }
    return occurredAt;
  }

  private record Envelope(
      UUID eventId, String type, UUID orderId, int aggregateVersion, Instant occurredAt) {}
}
