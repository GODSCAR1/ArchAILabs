package com.codeja.master_acdc.ordering;

import static org.assertj.core.api.Assertions.assertThat;

import java.math.BigDecimal;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.UUID;
import org.bson.Document;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.data.mongodb.core.query.Query;
import tools.jackson.databind.node.ObjectNode;

class DailySalesRebuildIT extends OrderProjectionTestSupport {
  private static final String CONTRIBUTIONS = "daily_sales_contributions";
  private static final String DAYS = "daily_sales";
  private static final String DAILY_GROUP = "daily-sales-projector";
  private static final String DAILY_PROJECTOR = "dailySalesProjectionListener";
  private static final Instant AT = Instant.parse("2031-02-01T10:00:00Z");

  @Test
  @DisplayName("Pausa y reconstrucción conservan el resultado")
  void should_rebuild_same_totals_and_failures_when_projection_is_replayed_from_history()
      throws Exception {
    UUID first = UUID.randomUUID();
    UUID missing = UUID.randomUUID();
    UUID outOfOrder = UUID.randomUUID();
    publish(first, 3, "OrderConfirmed", AT, confirmedPayload(new BigDecimal("19.95")));
    publish(first, 3, "OrderConfirmed", AT, confirmedPayload(new BigDecimal("19.95")));
    appendLegacy("order.confirmed.v1", missing, 3, AT.plusSeconds(1800), null);
    appendLegacy("order.refunded.v1", outOfOrder, 4, AT.plusSeconds(7200), null);
    appendLegacy("order.confirmed.v1", outOfOrder, 3, AT.plusSeconds(3600), new BigDecimal("5.00"));
    awaitOrderProjections();
    int rejections = legacyPass.run();
    var dayBefore = mongo.findById("2031-02-01", Document.class, DAYS);
    assertThat(dayBefore).containsEntry("paidOrderCount", 2L);
    assertThat(total(dayBefore)).isEqualByComparingTo("24.95");
    var detailsBefore = mongo.findAll(Document.class, "order_details");

    stopListener(DAILY_PROJECTOR);
    try {
      mongo.remove(new Query(), CONTRIBUTIONS);
      mongo.remove(new Query(), DAYS);
      resetGroup(DAILY_GROUP);
      assertThat(mongo.getCollection(DAYS).countDocuments()).isZero();
    } finally {
      startListener(DAILY_PROJECTOR);
    }

    assertThat(legacyPass.run()).isEqualTo(rejections);
    awaitOrderProjections();
    assertThat(rejections).isEqualTo(1);
    assertThat(mongo.findById("2031-02-01", Document.class, DAYS)).isEqualTo(dayBefore);
    assertThat(mongo.findById(first, Document.class, CONTRIBUTIONS)).isNotNull();
    assertThat(mongo.findById(outOfOrder, Document.class, CONTRIBUTIONS)).isNotNull();
    assertThat(mongo.findById(missing, Document.class, CONTRIBUTIONS)).isNull();
    assertThat(mongo.findAll(Document.class, "order_details")).isEqualTo(detailsBefore);
  }

  private void appendLegacy(
      String type, UUID order, int version, Instant occurredAt, BigDecimal fixedAmount) {
    ObjectNode payload =
        JSON.createObjectNode()
            .put("type", type)
            .put("orderId", order.toString())
            .put("aggregateVersion", version)
            .put("occurredAt", occurredAt.toString());
    if ("order.confirmed.v1".equals(type)) {
      payload.put("fromStatus", "PAYING").put("toStatus", "PAID");
      if (fixedAmount != null) {
        payload.put("fixedAmount", fixedAmount);
      }
    } else {
      payload.put("fromStatus", "PAID").put("toStatus", "REFUNDED");
    }
    jdbc.update(
        """
        insert into outbox_event
        (aggregate_id, aggregate_version, event_type, payload, occurred_at, created_at)
        values (?, ?, ?, cast(? as jsonb), ?, now() - interval '3 seconds')
        """,
        order,
        version,
        type,
        JSON.writeValueAsString(payload),
        Timestamp.from(occurredAt));
  }

  private ObjectNode confirmedPayload(BigDecimal amount) {
    ObjectNode payload =
        JSON.createObjectNode()
            .put("fromStatus", "PAYING")
            .put("toStatus", "PAID")
            .put("fixedAmount", amount);
    payload.putArray("lines").addObject().put("productId", product.toString()).put("quantity", 3);
    return payload;
  }

  private BigDecimal total(Document day) {
    Object amount = day.get("totalAmount");
    return amount instanceof org.bson.types.Decimal128 decimal
        ? decimal.bigDecimalValue()
        : (BigDecimal) amount;
  }
}
