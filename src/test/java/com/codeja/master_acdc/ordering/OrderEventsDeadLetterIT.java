package com.codeja.master_acdc.ordering;

import static org.assertj.core.api.Assertions.assertThat;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.time.Instant;
import java.util.UUID;
import org.bson.Document;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import tools.jackson.databind.node.ObjectNode;

class OrderEventsDeadLetterIT extends OrderProjectionTestSupport {
  @ParameterizedTest
  @CsvSource({
    "version,1.5",
    "version,1.000000000000000000000000001",
    "aggregateVersion,1.5",
    "aggregateVersion,1.000000000000000000000000001"
  })
  void should_send_to_dlt_without_truncation_when_envelope_version_has_fraction(
      String field, String value) throws Exception {
    String source =
        Files.readString(Path.of("api/events/order-checkout-progressed.v1.example.json"))
            .replace("1f0a0fbb-2f6a-4b6e-9b42-6f6c2b8f5c11", id.toString())
            .replace("\"" + field + "\": 1", "\"" + field + "\": " + value);
    var order = UUID.fromString(JSON.readTree(source).path("orderId").asText());
    byte[] bytes = source.getBytes(StandardCharsets.UTF_8);
    publishRaw(0, order.toString(), bytes);
    var deadLetter = awaitDlt(order.toString(), Duration.ofSeconds(30)).orElseThrow();
    assertThat(deadLetter.value()).isEqualTo(bytes);
    awaitOrderProjections();
    assertThat(mongo.findById(order, Document.class, "order_summaries")).isNull();
    assertThat(mongo.findById(order, Document.class, "order_details")).isNull();
    assertThat(mongo.findAll(Document.class, "daily_sales_contributions")).isEmpty();
  }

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
