package com.codeja.master_acdc.ordering;

import static org.assertj.core.api.Assertions.assertThat;

import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.bson.Document;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.node.ObjectNode;

class OrderRejectedProjectionIT extends OrderProjectionTestSupport {

  @Test
  @DisplayName("Rechazo actualiza resumen detalle e historial")
  void should_update_summary_detail_and_history_when_rejection_arrives() {
    seedPlaced();
    awaitOrderProjections();
    var ordersBefore = orders();
    var stockBefore = stock();

    publishRejection(id, 2, AT.plusSeconds(2), product, 3);
    awaitOrderProjections();

    assertSummary("REJECTED", 2);
    var detail = detail();
    assertThat(detail)
        .containsEntry("status", "REJECTED")
        .containsEntry("version", 2)
        .containsEntry("snapshotComplete", true)
        .containsEntry("customerName", "Ana")
        .doesNotContainKeys("reason", "sagaId");
    assertThat(historyStatuses()).containsExactlyInAnyOrder("PENDING", "REJECTED");
    assertThat(historyEntry("REJECTED").getDate("at").toInstant()).isEqualTo(AT.plusSeconds(2));
    assertThat(detail.get("rejection", Document.class))
        .containsEntry("reason", "INSUFFICIENT_STOCK")
        .containsEntry("aggregateVersion", 2);
    var rejectionHistory =
        detail.getList("eventHistory", Document.class).stream()
            .filter(entry -> "OrderRejected".equals(entry.getString("type")))
            .toList();
    assertThat(rejectionHistory).hasSize(1);
    var metadata = rejectionHistory.getFirst().get("rejection", Document.class);
    assertThat(metadata.get("sagaId"))
        .isEqualTo(detail.get("rejection", Document.class).get("sagaId"));
    assertThat(metadata.getString("reason")).isEqualTo("INSUFFICIENT_STOCK");
    assertThat(orders()).isEqualTo(ordersBefore);
    assertThat(stock()).isEqualTo(stockBefore);
    assertThat(awaitDlt(id.toString(), Duration.ofSeconds(2))).isEmpty();
  }

  @Test
  @DisplayName("Rechazo duplicado no repite historia ni estado")
  void should_not_repeat_history_or_state_when_rejection_is_duplicated() {
    seedPlaced();
    awaitOrderProjections();
    var ordersBefore = orders();
    var stockBefore = stock();
    byte[] rejection = rejectionBytes(id, 2, AT.plusSeconds(2), product, 3);

    publishRaw(0, id.toString(), rejection);
    publishRaw(0, id.toString(), rejection);
    awaitOrderProjections();

    assertSummary("REJECTED", 2);
    assertThat(historyStatuses()).containsExactlyInAnyOrder("PENDING", "REJECTED");
    assertThat(orders()).isEqualTo(ordersBefore);
    assertThat(stock()).isEqualTo(stockBefore);
    assertThat(awaitDlt(id.toString(), Duration.ofSeconds(2))).isEmpty();
  }

  @Test
  @DisplayName("Creación tardía completa el rechazo sin regresión")
  void should_complete_rejection_without_regression_when_creation_arrives_late() {
    seedOrderRows();
    var ordersBefore = orders();
    var stockBefore = stock();

    publishRejection(id, 2, AT.plusSeconds(2), product, 3);
    awaitOrderProjections();
    assertThat(summary())
        .containsEntry("snapshotComplete", false)
        .containsEntry("status", "REJECTED")
        .containsEntry("version", 2);

    publishPlaced();
    awaitOrderProjections();

    assertSummary("REJECTED", 2);
    assertThat(detail())
        .containsEntry("snapshotComplete", true)
        .containsEntry("customerName", "Ana")
        .containsEntry("version", 2);
    assertThat(historyStatuses()).containsExactlyInAnyOrder("PENDING", "REJECTED");
    assertThat(historyEntry("PENDING").getDate("at").toInstant()).isEqualTo(AT);
    assertThat(historyEntry("REJECTED").getDate("at").toInstant()).isEqualTo(AT.plusSeconds(2));
    assertThat(orders()).isEqualTo(ordersBefore);
    assertThat(stock()).isEqualTo(stockBefore);
    assertThat(awaitDlt(id.toString(), Duration.ofSeconds(2))).isEmpty();
  }

  @Test
  @DisplayName("Rechazo antiguo solo completa la historia")
  void should_only_complete_history_when_older_rejection_arrives() {
    seedPlaced();
    awaitOrderProjections();
    publish(id, 3, "OrderConfirmed", AT.plusSeconds(3), confirmedPayload());
    awaitOrderProjections();
    assertSummary("PAID", 3);
    var ordersBefore = orders();
    var stockBefore = stock();

    publishRejection(id, 2, AT.plusSeconds(2), product, 3);
    awaitOrderProjections();

    assertSummary("PAID", 3);
    assertThat(historyStatuses()).containsExactlyInAnyOrder("PENDING", "PAID", "REJECTED");
    assertThat(orders()).isEqualTo(ordersBefore);
    assertThat(stock()).isEqualTo(stockBefore);
    assertThat(awaitDlt(id.toString(), Duration.ofSeconds(2))).isEmpty();
  }

  @Test
  @DisplayName("Consumidores activos aceptan rechazo con campos adicionales")
  void should_accept_rejection_with_extra_fields_when_active_consumers_receive_it() {
    seedPlaced();
    awaitOrderProjections();
    var ordersBefore = orders();
    var stockBefore = stock();
    var dailySalesBefore = mongo.findAll(Document.class, "daily_sales");
    var contributionsBefore = mongo.findAll(Document.class, "daily_sales_contributions");

    publishRaw(0, id.toString(), rejectionWithExtraFields());
    awaitOrderProjections();

    assertSummary("REJECTED", 2);
    assertThat(detail())
        .containsEntry("status", "REJECTED")
        .containsEntry("version", 2)
        .containsEntry("snapshotComplete", true)
        .doesNotContainKeys("reason", "sagaId", "traceId", "postalCode");
    assertThat(historyStatuses()).containsExactlyInAnyOrder("PENDING", "REJECTED");
    assertThat(mongo.findAll(Document.class, "daily_sales")).isEqualTo(dailySalesBefore);
    assertThat(mongo.findAll(Document.class, "daily_sales_contributions"))
        .isEqualTo(contributionsBefore);
    assertThat(mongo.findById(id, Document.class, "daily_sales_contributions")).isNull();
    assertThat(orders()).isEqualTo(ordersBefore);
    assertThat(stock()).isEqualTo(stockBefore);
    assertThat(awaitDlt(id.toString(), Duration.ofSeconds(2))).isEmpty();
  }

  @Test
  @DisplayName("Rechazo no crea ni resta ventas diarias")
  void should_not_create_or_subtract_daily_sales_when_rejection_arrives() {
    seedPlaced();
    awaitOrderProjections();
    publish(id, 3, "OrderConfirmed", AT.plusSeconds(3), confirmedPayload());
    awaitOrderProjections();
    var dayBefore = mongo.findById("2026-12-01", Document.class, "daily_sales");
    var contributionsBefore = mongo.findAll(Document.class, "daily_sales_contributions");
    var ordersBefore = orders();
    var stockBefore = stock();
    var rejectedOrder = UUID.randomUUID();

    publishRejection(rejectedOrder, 2, AT.plusSeconds(4), product, 3);
    awaitOrderProjections();

    assertThat(mongo.findById("2026-12-01", Document.class, "daily_sales")).isEqualTo(dayBefore);
    assertThat(mongo.findAll(Document.class, "daily_sales_contributions"))
        .isEqualTo(contributionsBefore);
    assertThat(mongo.findById(rejectedOrder, Document.class, "daily_sales_contributions")).isNull();
    assertThat(orders()).isEqualTo(ordersBefore);
    assertThat(stock()).isEqualTo(stockBefore);
    assertThat(awaitDlt(rejectedOrder.toString(), Duration.ofSeconds(2))).isEmpty();
  }

  private void assertSummary(String status, int version) {
    assertThat(summary())
        .containsEntry("status", status)
        .containsEntry("version", version)
        .containsEntry("snapshotComplete", true)
        .containsEntry("customerName", "Ana")
        .doesNotContainKeys("reason", "sagaId");
  }

  private Document summary() {
    var summary = mongo.findById(id, Document.class, "order_summaries");
    assertThat(summary).isNotNull();
    return summary;
  }

  private Document detail() {
    var detail = mongo.findById(id, Document.class, "order_details");
    assertThat(detail).isNotNull();
    return detail;
  }

  private List<String> historyStatuses() {
    var history = detail().getList("history", Document.class);
    assertThat(history).doesNotHaveDuplicates();
    return history.stream().map(entry -> entry.getString("status")).toList();
  }

  private Document historyEntry(String status) {
    return detail().getList("history", Document.class).stream()
        .filter(entry -> status.equals(entry.getString("status")))
        .findFirst()
        .orElseThrow();
  }

  private List<Map<String, Object>> orders() {
    return jdbc.queryForList("select * from orders order by id");
  }

  private List<Map<String, Object>> stock() {
    return jdbc.queryForList("select * from stock order by product_id");
  }

  private void publishPlaced() {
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
    publish(id, 1, "OrderPlaced", AT, payload);
  }

  private ObjectNode confirmedPayload() {
    ObjectNode payload =
        JSON.createObjectNode()
            .put("fromStatus", "PAYING")
            .put("toStatus", "PAID")
            .put("fixedAmount", new BigDecimal("25.30"));
    payload.putArray("lines").addObject().put("productId", product.toString()).put("quantity", 3);
    return payload;
  }

  private void publishRejection(
      UUID orderId, int version, Instant occurredAt, UUID productId, int quantity) {
    publish(orderId, version, "OrderRejected", occurredAt, rejectionPayload(productId, quantity));
  }

  private byte[] rejectionBytes(
      UUID orderId, int version, Instant occurredAt, UUID productId, int quantity) {
    String message =
        JSON.createObjectNode()
            .put("eventId", UUID.randomUUID().toString())
            .put("type", "OrderRejected")
            .put("version", 1)
            .put("occurredAt", occurredAt.toString())
            .put("orderId", orderId.toString())
            .put("aggregateVersion", version)
            .set("payload", rejectionPayload(productId, quantity))
            .toString();
    return message.getBytes(StandardCharsets.UTF_8);
  }

  private ObjectNode rejectionPayload(UUID productId, int quantity) {
    ObjectNode payload =
        JSON.createObjectNode()
            .put("fromStatus", "PENDING")
            .put("toStatus", "REJECTED")
            .put("sagaId", UUID.randomUUID().toString())
            .put("reason", "INSUFFICIENT_STOCK");
    payload
        .putArray("lines")
        .addObject()
        .put("productId", productId.toString())
        .put("quantity", quantity);
    return payload;
  }

  private byte[] rejectionWithExtraFields() {
    ObjectNode payload = rejectionPayload(product, 3);
    payload.put("postalCode", "28001");
    String message =
        JSON.createObjectNode()
            .put("eventId", UUID.randomUUID().toString())
            .put("type", "OrderRejected")
            .put("version", 1)
            .put("occurredAt", AT.plusSeconds(2).toString())
            .put("orderId", id.toString())
            .put("aggregateVersion", 2)
            .put("traceId", UUID.randomUUID().toString())
            .set("payload", payload)
            .toString();
    return message.getBytes(StandardCharsets.UTF_8);
  }
}
