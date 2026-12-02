package com.codeja.master_acdc.ordering.infrastructure.adapters.in.projection;

import static com.codeja.master_acdc.ordering.infrastructure.adapters.in.projection.OrderProjectionJson.fixedAmount;
import static com.codeja.master_acdc.ordering.infrastructure.adapters.in.projection.OrderProjectionJson.integer;
import static com.codeja.master_acdc.ordering.infrastructure.adapters.in.projection.OrderProjectionJson.nullableText;
import static com.codeja.master_acdc.ordering.infrastructure.adapters.in.projection.OrderProjectionJson.text;

import com.codeja.master_acdc.ordering.application.port.OrderProjectionEvent;
import com.codeja.master_acdc.ordering.domain.model.OrderStatus;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.Optional;
import java.util.UUID;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

final class OrderProjectionPayloadMapper {
  private static final JsonMapper JSON = JsonMapper.builder().build();

  private OrderProjectionPayloadMapper() {}

  static OrderProjectionEvent fromEnvelope(OrderProjectionEnvelope row) {
    try {
      JsonNode payload = JSON.readTree(row.payload());
      var header =
          new OrderProjectionEvent.Header(
              text(payload, "type"),
              UUID.fromString(text(payload, "orderId")),
              integer(payload, "aggregateVersion"),
              Instant.parse(text(payload, "occurredAt")));
      // TIMESTAMPTZ redondea a microsegundos; el JSON conserva la precisión original.
      if (!header.type().equals(row.type())
          || !header.orderId().equals(row.orderId())
          || header.aggregateVersion() != row.version()
          || !header
              .occurredAt()
              .plusNanos(500)
              .truncatedTo(ChronoUnit.MICROS)
              .equals(row.occurredAt())) {
        throw new IllegalArgumentException("inconsistent-event-envelope");
      }
      return event(header, payload);
    } catch (JacksonException | java.time.format.DateTimeParseException invalid) {
      throw new IllegalArgumentException("invalid-event-payload", invalid);
    }
  }

  private static OrderProjectionEvent event(OrderProjectionEvent.Header header, JsonNode payload) {
    return switch (header.type()) {
      case "order.placed.v1" -> snapshot(header, payload, false);
      case "order.imported.v1" -> snapshot(header, payload, true);
      case "order.payment-started.v1",
          "order.payment-abandoned.v1",
          "order.cancelled.v1",
          "order.refunded.v1" ->
          transition(header, payload);
      case "order.confirmed.v1" -> confirmed(header, payload);
      default -> throw new IllegalArgumentException("unsupported-event-type");
    };
  }

  private static OrderProjectionEvent snapshot(
      OrderProjectionEvent.Header header, JsonNode payload, boolean imported) {
    if (header.aggregateVersion() != 1 || !payload.path("lines").isArray()) {
      throw new IllegalArgumentException("invalid-snapshot");
    }
    var lines = new ArrayList<OrderProjectionEvent.Line>();
    var ids = new HashSet<UUID>();
    for (JsonNode line : payload.path("lines")) {
      UUID product = UUID.fromString(text(line, "productId"));
      if (!ids.add(product)) {
        throw new IllegalArgumentException("duplicate-snapshot-product");
      }
      lines.add(
          new OrderProjectionEvent.Line(
              product, integer(line, "quantity"), nullableText(line, "productName")));
    }
    String placed = nullableText(payload, "placedAt");
    var snapshot =
        new OrderProjectionEvent.Snapshot(
            UUID.fromString(text(payload, "customerId")),
            nullableText(payload, "customerName"),
            placed == null ? null : Instant.parse(placed),
            lines,
            imported);
    validateSnapshot(header, snapshot);
    return new OrderProjectionEvent(
        header,
        imported ? OrderStatus.valueOf(text(payload, "status")) : OrderStatus.PENDING,
        Optional.of(snapshot),
        Optional.empty());
  }

  private static void validateSnapshot(
      OrderProjectionEvent.Header header, OrderProjectionEvent.Snapshot snapshot) {
    if (snapshot.imported()) {
      if (snapshot.placedAt() != null
          || snapshot.lines().stream().anyMatch(l -> l.productName() != null)) {
        throw new IllegalArgumentException("invalid-imported-snapshot");
      }
    } else if (!header.occurredAt().equals(snapshot.placedAt()) || snapshot.lines().isEmpty()) {
      throw new IllegalArgumentException("invalid-placed-snapshot");
    }
  }

  private static OrderProjectionEvent confirmed(
      OrderProjectionEvent.Header header, JsonNode payload) {
    return transition(header, payload, fixedAmount(payload));
  }

  private static OrderProjectionEvent transition(
      OrderProjectionEvent.Header header, JsonNode payload) {
    return transition(header, payload, Optional.empty());
  }

  private static OrderProjectionEvent transition(
      OrderProjectionEvent.Header header, JsonNode payload, Optional<String> fixedAmount) {
    OrderStatus.valueOf(text(payload, "fromStatus"));
    if (header.aggregateVersion() < 2) {
      throw new IllegalArgumentException("invalid-transition-version");
    }
    return new OrderProjectionEvent(
        header, OrderStatus.valueOf(text(payload, "toStatus")), Optional.empty(), fixedAmount);
  }
}
