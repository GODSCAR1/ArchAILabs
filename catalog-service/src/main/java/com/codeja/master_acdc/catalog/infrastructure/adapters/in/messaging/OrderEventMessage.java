package com.codeja.master_acdc.catalog.infrastructure.adapters.in.messaging;

import java.time.Instant;
import java.util.List;
import java.util.UUID;
import org.jspecify.annotations.Nullable;

/**
 * Sobre de integración deserializado de {@code ordering.order-events}. No declara {@code
 * customerId} ni {@code customerName}: Jackson ignora los campos desconocidos (ADR 0019).
 */
public record OrderEventMessage(
    UUID eventId,
    String type,
    int version,
    Instant occurredAt,
    UUID orderId,
    int aggregateVersion,
    @Nullable Payload payload) {

  /** Cuerpo del evento: estado previo, destino y líneas con producto y cantidad. */
  record Payload(@Nullable String fromStatus, @Nullable String toStatus, List<Line> lines) {

    Payload {
      lines = lines == null ? List.of() : List.copyOf(lines);
    }
  }

  /** Línea del pedido; el nombre del producto no se mapea. */
  record Line(UUID productId, int quantity) {}
}
