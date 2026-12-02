package com.codeja.master_acdc.ordering.application.port;

import com.codeja.master_acdc.ordering.domain.model.OrderStatus;
import java.time.Instant;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;

/** Payload durable validado; no es un evento ni un agregado de dominio. */
public record OrderProjectionEvent(
    Header header, OrderStatus status, Optional<Snapshot> snapshot, Optional<String> fixedAmount) {
  public OrderProjectionEvent {
    Objects.requireNonNull(header, "Validated event header is required");
    Objects.requireNonNull(status, "Validated event status is required");
    Objects.requireNonNull(snapshot, "Snapshot presence must be explicit");
    Objects.requireNonNull(fixedAmount, "Confirmed amount presence must be explicit");
  }

  public record Header(String type, UUID orderId, int aggregateVersion, Instant occurredAt) {
    public Header {
      Objects.requireNonNull(type, "Validated event type is required");
      Objects.requireNonNull(orderId, "Validated event order id is required");
      Objects.requireNonNull(occurredAt, "Validated event occurrence time is required");
      if (aggregateVersion < 1) {
        throw new IllegalArgumentException("invalid-event-version");
      }
    }
  }

  public record Snapshot(
      UUID customerId, String customerName, Instant placedAt, List<Line> lines, boolean imported) {
    public Snapshot {
      Objects.requireNonNull(customerId, "Validated snapshot customer id is required");
      lines = List.copyOf(lines);
    }
  }

  public record Line(UUID productId, int quantity, String productName) {
    public Line {
      Objects.requireNonNull(productId, "Validated snapshot product id is required");
      if (quantity < 1) {
        throw new IllegalArgumentException("invalid-event-quantity");
      }
    }
  }
}
