package com.codeja.master_acdc.ordering.application.port;

import com.codeja.master_acdc.ordering.domain.model.OrderStatus;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;

public record OrderDetailWithNames(
    UUID id, OrderStatus status, List<Line> lines, Metadata metadata) {
  public OrderDetailWithNames {
    lines = List.copyOf(lines);
    Objects.requireNonNull(metadata, "Detail metadata is required");
  }

  /** Metadatos de lectura agrupados para no superar el límite de parámetros. */
  public record Metadata(int version, boolean catalogAvailable, Optional<String> rejectionReason) {
    public Metadata {
      Objects.requireNonNull(rejectionReason, "Rejection reason presence must be explicit");
    }
  }

  public record Line(UUID productId, int quantity, String productName) {}
}
