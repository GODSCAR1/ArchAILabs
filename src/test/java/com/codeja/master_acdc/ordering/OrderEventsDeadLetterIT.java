package com.codeja.master_acdc.ordering;

import static org.assertj.core.api.Assertions.assertThat;

import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.Instant;
import java.util.UUID;
import org.bson.Document;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.node.ObjectNode;

class OrderEventsDeadLetterIT extends OrderProjectionTestSupport {
  @Test
  @DisplayName("Versión de contrato no soportada va al topic de fallos sin reintentos")
  void should_send_unsupported_version_to_dlt_when_contract_version_is_not_one() {
    UUID order = UUID.randomUUID();
    Instant at = Instant.parse("2031-04-01T10:00:00Z");
    publishRaw(0, order.toString(), unsupportedVersion(order, at).getBytes(StandardCharsets.UTF_8));
    assertThat(awaitDlt(order.toString(), Duration.ofSeconds(30))).isPresent();
    assertThat(mongo.findById(order, Document.class, "order_summaries")).isNull();
    assertThat(mongo.findById(order, Document.class, "order_details")).isNull();
  }

  private String unsupportedVersion(UUID order, Instant at) {
    ObjectNode payload =
        JSON.createObjectNode()
            .put("customerId", UUID.randomUUID().toString())
            .put("customerName", "Ana")
            .put("placedAt", at.toString());
    payload
        .putArray("lines")
        .addObject()
        .put("productId", UUID.randomUUID().toString())
        .put("quantity", 1)
        .put("productName", "Producto");
    return JSON.createObjectNode()
        .put("eventId", UUID.randomUUID().toString())
        .put("type", "OrderPlaced")
        .put("version", 99)
        .put("occurredAt", at.toString())
        .put("orderId", order.toString())
        .put("aggregateVersion", 1)
        .set("payload", payload)
        .toString();
  }
}
