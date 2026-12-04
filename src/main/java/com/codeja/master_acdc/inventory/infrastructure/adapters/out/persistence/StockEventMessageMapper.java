package com.codeja.master_acdc.inventory.infrastructure.adapters.out.persistence;

import java.time.Instant;
import java.util.UUID;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ObjectNode;

/** Sobre de integración de un cambio de saldo (ADR 0020); no conoce Kafka ni Spring. */
final class StockEventMessageMapper {
  private static final JsonMapper JSON = JsonMapper.builder().build();

  private StockEventMessageMapper() {}

  static String toMessage(
      UUID eventId, UUID productId, int available, long stockVersion, Instant occurredAt) {
    ObjectNode message = JSON.createObjectNode();
    message.put("eventId", eventId.toString());
    message.put("type", "StockLevelChanged");
    message.put("version", 1);
    message.put("occurredAt", occurredAt.toString());
    message.put("productId", productId.toString());
    message.put("stockVersion", stockVersion);
    message.putObject("payload").put("available", available);
    return JSON.writeValueAsString(message);
  }
}
