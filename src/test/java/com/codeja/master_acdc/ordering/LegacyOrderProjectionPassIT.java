package com.codeja.master_acdc.ordering;

import static org.assertj.core.api.Assertions.assertThat;

import java.sql.Timestamp;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.bson.Document;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.node.ObjectNode;

class LegacyOrderProjectionPassIT extends OrderProjectionTestSupport {
  @Test
  @DisplayName("La pasada legada procesa solo los eventos fuera del topic")
  void should_process_only_events_outside_topic_when_pass_runs() {
    seedOrderRows();
    OrderReadModelFixtures.capture(jdbc, Map.of(product, "Producto"));
    UUID other = UUID.randomUUID();
    publish(other, 1, "OrderPlaced", AT, placedPayload());
    assertThat(legacyPass.run()).isZero();
    assertThat(mongo.findById(id, Document.class, "order_details"))
        .containsEntry("snapshotComplete", true);
    assertThat(mongo.findById(other, Document.class, "order_details")).isNull();
    publishPendingEvents();
    awaitProjectionConsumers();
    assertThat(mongo.findById(other, Document.class, "order_details"))
        .containsEntry("snapshotComplete", true);
  }

  @Test
  @DisplayName("La pasada legada informa cuántos eventos rechazó")
  void should_report_rejected_events_when_pass_runs() {
    seedOrderRows();
    OrderReadModelFixtures.capture(jdbc, Map.of(product, "Producto"));
    UUID invalid = appendLegacy("{\"private\":\"pii-marker@example.com\"}");
    UUID noAmount = appendConfirmedWithoutAmount();
    assertThat(legacyPass.run()).isEqualTo(2);
    assertThat(mongo.findById(id, Document.class, "order_details"))
        .containsEntry("snapshotComplete", true);
    assertThat(mongo.findById(invalid, Document.class, "order_summaries")).isNull();
    assertThat(mongo.findById(noAmount, Document.class, "order_details")).isNotNull();
    assertThat(jdbc.queryForObject("select count(*) from projection_failure", Integer.class))
        .isZero();
  }

  @Test
  @DisplayName("Un rechazo de ventas diarias no impide resumen ni detalle")
  void should_project_confirmation_when_daily_sales_rejects_missing_amount() {
    UUID order = appendConfirmedWithoutAmount();
    assertThat(legacyPass.run()).isEqualTo(1);
    for (String collection : List.of("order_summaries", "order_details")) {
      assertThat(mongo.findById(order, Document.class, collection))
          .containsEntry("status", "PAID")
          .containsEntry("version", 3);
    }
    assertThat(mongo.getCollection("daily_sales").countDocuments()).isZero();
    assertThat(mongo.getCollection("daily_sales_contributions").countDocuments()).isZero();
  }

  private UUID appendLegacy(String payload) {
    UUID order = UUID.randomUUID();
    jdbc.update(
        """
        insert into outbox_event (aggregate_id, aggregate_version, event_type, payload, occurred_at)
        values (?, 3, 'order.confirmed.v1', cast(? as jsonb), ?)
        """,
        order,
        payload,
        Timestamp.from(AT));
    return order;
  }

  private UUID appendConfirmedWithoutAmount() {
    UUID order = UUID.randomUUID();
    ObjectNode payload =
        JSON.createObjectNode()
            .put("type", "order.confirmed.v1")
            .put("orderId", order.toString())
            .put("aggregateVersion", 3)
            .put("occurredAt", AT.toString())
            .put("fromStatus", "PAYING")
            .put("toStatus", "PAID");
    jdbc.update(
        """
        insert into outbox_event
        (aggregate_id, aggregate_version, event_type, payload, occurred_at)
        values (?, 3, 'order.confirmed.v1', cast(? as jsonb), ?)
        """,
        order,
        JSON.writeValueAsString(payload),
        Timestamp.from(AT));
    return order;
  }

  private ObjectNode placedPayload() {
    ObjectNode payload =
        JSON.createObjectNode()
            .put("customerId", customer.toString())
            .put("customerName", "Ana")
            .put("placedAt", AT.toString());
    payload
        .putArray("lines")
        .addObject()
        .put("productId", product.toString())
        .put("quantity", 3)
        .put("productName", "Producto");
    return payload;
  }
}
