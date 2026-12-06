package com.codeja.master_acdc.inventory.infrastructure.adapters.out.persistence;

import com.codeja.master_acdc.inventory.domain.event.StockRejected;
import com.codeja.master_acdc.inventory.domain.event.StockReleased;
import com.codeja.master_acdc.inventory.domain.event.StockReservationEvent;
import com.codeja.master_acdc.inventory.domain.event.StockReserved;
import java.time.Instant;
import java.util.UUID;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ObjectNode;

/** Sobre contractual v1 de las respuestas de checkout de Inventario (docs/events.md). */
final class StockReservationReplyMapper {
  private static final JsonMapper JSON = JsonMapper.builder().build();

  private StockReservationReplyMapper() {}

  static String toMessage(UUID eventId, Instant occurredAt, StockReservationEvent event) {
    ObjectNode message = JSON.createObjectNode();
    message.put("eventId", eventId.toString());
    message.put("type", type(event));
    message.put("version", 1);
    message.put("occurredAt", occurredAt.toString());
    message.put("sagaId", event.sagaId().toString());
    ObjectNode payload = message.putObject("payload");
    if (event instanceof StockRejected rejected) {
      payload.put("reason", rejected.reason().name());
    }
    return JSON.writeValueAsString(message);
  }

  private static String type(StockReservationEvent event) {
    return switch (event) {
      case StockReserved reserved -> "StockReserved";
      case StockRejected rejected -> "StockRejected";
      case StockReleased released -> "StockReleased";
    };
  }
}
