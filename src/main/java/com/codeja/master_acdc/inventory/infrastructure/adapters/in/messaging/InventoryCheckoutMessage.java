package com.codeja.master_acdc.inventory.infrastructure.adapters.in.messaging;

import java.util.List;
import java.util.UUID;
import org.jspecify.annotations.Nullable;

/** Sobre v1 de un comando de checkout deserializado sin confiar en cabeceras de tipos Java. */
public record InventoryCheckoutMessage(
    @Nullable UUID eventId,
    @Nullable String type,
    @Nullable Integer version,
    @Nullable String occurredAt,
    @Nullable UUID sagaId,
    @Nullable UUID orderId,
    @Nullable Payload payload) {

  record Payload(@Nullable List<Line> lines) {
    Payload {
      lines = lines == null ? null : List.copyOf(lines);
    }
  }

  record Line(@Nullable UUID productId, @Nullable Integer quantity) {}
}
