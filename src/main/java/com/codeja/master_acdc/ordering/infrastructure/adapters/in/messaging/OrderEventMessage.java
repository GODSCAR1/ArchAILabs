package com.codeja.master_acdc.ordering.infrastructure.adapters.in.messaging;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import org.jspecify.annotations.Nullable;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.annotation.JsonDeserialize;

/** Sobre de integración deserializado de {@code ordering.order-events} (ADR 0019). */
record OrderEventMessage(
    UUID eventId,
    String type,
    @JsonDeserialize(using = OrderEventVersionDeserializer.class) int version,
    Instant occurredAt,
    UUID orderId,
    @JsonDeserialize(using = OrderEventVersionDeserializer.class) int aggregateVersion,
    @JsonDeserialize(using = OrderEventPayloadDeserializer.class) @Nullable JsonNode payload) {

  /** Cuerpo del evento: cliente, líneas, estado y el importe fijado de la confirmación. */
  record Payload(
      @Nullable UUID customerId,
      @Nullable String customerName,
      @Nullable Instant placedAt,
      @Nullable String fromStatus,
      @Nullable String toStatus,
      @Nullable BigDecimal fixedAmount,
      @Nullable List<Line> lines) {

    Payload {
      lines = lines == null ? null : List.copyOf(lines);
    }
  }

  /** Línea del pedido con el nombre del producto que guardan las vistas. */
  record Line(UUID productId, int quantity, @Nullable String productName) {}
}
