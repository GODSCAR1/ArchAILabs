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
import com.codeja.master_acdc.ordering.domain.model.OrderStatus;
import java.time.Instant;
import java.util.UUID;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ObjectNode;

final class OrderEventMapper {
  private static final JsonMapper JSON = JsonMapper.builder().build();

  private OrderEventMapper() {}

  public static OrderEventRow toRow(OrderEvent event) {
    ObjectNode payload = payload(event);
    return new OrderEventRow(
        UUID.fromString(payload.path("orderId").asText()),
        payload.path("aggregateVersion").asInt(),
        payload.path("type").asText(),
        JSON.writeValueAsString(payload),
        Instant.parse(payload.path("occurredAt").asText()));
  }

  private static ObjectNode payload(OrderEvent event) {
    return switch (event) {
      case OrderPlaced placed -> placed(placed);
      case OrderPaymentStarted started ->
          transition(
              base(
                  "order.payment-started.v1",
                  started.orderId(),
                  started.aggregateVersion(),
                  started.occurredAt()),
              OrderStatus.PENDING,
              OrderStatus.PAYING);
      case OrderPaymentAbandoned abandoned ->
          transition(
              base(
                  "order.payment-abandoned.v1",
                  abandoned.orderId(),
                  abandoned.aggregateVersion(),
                  abandoned.occurredAt()),
              OrderStatus.PAYING,
              OrderStatus.PENDING);
      case OrderConfirmed confirmed -> confirmed(confirmed);
      case OrderCancelled cancelled -> cancelled(cancelled);
      case OrderRejected rejected -> rejected(rejected);
      case OrderRefunded refunded ->
          transition(
              base(
                  "order.refunded.v1",
                  refunded.orderId(),
                  refunded.aggregateVersion(),
                  refunded.occurredAt()),
              refunded.fromStatus(),
              OrderStatus.REFUNDED);
    };
  }

  private static ObjectNode base(String type, UUID id, Integer version, Instant occurredAt) {
    if (version == null || version < 1 || occurredAt == null) {
      throw new IllegalArgumentException("New order events require version and occurrence time");
    }
    return JSON.createObjectNode()
        .put("type", type)
        .put("orderId", id.toString())
        .put("aggregateVersion", version)
        .put("occurredAt", occurredAt.toString());
  }

  private static ObjectNode transition(ObjectNode payload, OrderStatus from, OrderStatus to) {
    return payload.put("fromStatus", from.name()).put("toStatus", to.name());
  }

  private static ObjectNode placed(OrderPlaced event) {
    var creation = event.creation();
    var payload =
        base("order.placed.v1", event.orderId(), event.aggregateVersion(), creation.placedAt())
            .put("customerId", event.customerId().toString())
            .put("customerName", creation.customerName())
            .put("placedAt", creation.placedAt().toString());
    var lines = payload.putArray("lines");
    event
        .lines()
        .forEach(
            line ->
                lines
                    .addObject()
                    .put("productId", line.productId().toString())
                    .put("quantity", line.quantity())
                    .put("productName", creation.productNames().get(line.productId())));
    return payload;
  }

  private static ObjectNode confirmed(OrderConfirmed event) {
    OrderConfirmation confirmation = event.confirmation();
    OrderStatus from = confirmation == null ? OrderStatus.PAYING : confirmation.fromStatus();
    var payload =
        transition(
            base(
                "order.confirmed.v1",
                event.orderId(),
                event.aggregateVersion(),
                event.occurredAt()),
            from,
            OrderStatus.PAID);
    var products = payload.putArray("productIds");
    event.lines().forEach(line -> products.add(line.productId().toString()));
    if (confirmation != null) {
      payload.put("fixedAmount", confirmation.amount());
    }
    return payload;
  }

  private static ObjectNode rejected(OrderRejected event) {
    var payload =
        transition(
            base(
                "order.rejected.v1", event.orderId(), event.aggregateVersion(), event.occurredAt()),
            OrderStatus.PENDING,
            OrderStatus.REJECTED);
    payload.put("sagaId", event.rejection().sagaId().toString());
    payload.put("reason", event.rejection().reason().name());
    var lines = payload.putArray("lines");
    event
        .lines()
        .forEach(
            line ->
                lines
                    .addObject()
                    .put("productId", line.productId().toString())
                    .put("quantity", line.quantity()));
    return payload;
  }

  private static ObjectNode cancelled(OrderCancelled event) {
    var from = event.fromStatus();
    if (from == null) {
      throw new IllegalArgumentException("New cancellations require their previous status");
    }
    var payload =
        transition(
            base(
                "order.cancelled.v1",
                event.orderId(),
                event.aggregateVersion(),
                event.occurredAt()),
            from,
            OrderStatus.CANCELLED);
    var lines = payload.putArray("lines");
    event
        .lines()
        .forEach(
            line ->
                lines
                    .addObject()
                    .put("productId", line.productId().toString())
                    .put("quantity", line.quantity()));
    return payload;
  }
}

record OrderEventRow(
    UUID aggregateId, int version, String type, String payload, Instant occurredAt) {}
