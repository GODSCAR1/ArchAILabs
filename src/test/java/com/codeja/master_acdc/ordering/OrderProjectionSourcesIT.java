package com.codeja.master_acdc.ordering;

import static org.assertj.core.api.Assertions.assertThat;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.UUID;
import org.bson.Document;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.node.ObjectNode;

class OrderProjectionSourcesIT extends OrderProjectionTestSupport {
  @Test
  @DisplayName("Un pedido con eventos en ambas fuentes converge sin duplicar")
  void should_converge_when_order_has_events_in_both_sources() {
    seedPlaced();
    publish(
        id, 2, "OrderPaymentStarted", AT.plusSeconds(2), transitionPayload("PENDING", "PAYING"));
    publish(id, 3, "OrderConfirmed", AT.plusSeconds(3), confirmedPayload("PAYING", "PAID"));
    awaitOrderProjections();
    for (String collection : java.util.List.of("order_summaries", "order_details")) {
      assertThat(mongo.findById(id, Document.class, collection))
          .containsEntry("snapshotComplete", true)
          .containsEntry("status", "PAID")
          .containsEntry("version", 3);
    }
    var detail = mongo.findById(id, Document.class, "order_details");
    assertThat(detail.getList("lines", Document.class)).hasSize(1);
    assertThat(detail.getList("history", Document.class)).hasSize(3);
    assertThat(mongo.findById(id, Document.class, "order_summaries"))
        .containsEntry("lineCount", 1L);
  }

  @Test
  @DisplayName("Un pedido con eventos en ambas fuentes no duplica sus ventas")
  void should_not_duplicate_sales_when_order_has_events_in_both_sources() {
    seedPlaced();
    publish(
        id,
        3,
        "OrderConfirmed",
        Instant.parse("2031-03-01T10:00:00Z"),
        confirmedPayload("PAYING", "PAID"));
    awaitOrderProjections();
    var day = mongo.findById("2031-03-01", Document.class, "daily_sales");
    assertThat(day).containsEntry("paidOrderCount", 1L);
    Object amount = day.get("totalAmount");
    assertThat(
            amount instanceof org.bson.types.Decimal128 decimal
                ? decimal.bigDecimalValue()
                : (BigDecimal) amount)
        .isEqualByComparingTo("25.30");
    assertThat(jdbc.queryForObject("select available from stock", Integer.class)).isEqualTo(7);
  }

  private ObjectNode transitionPayload(String from, String to) {
    return JSON.createObjectNode().put("fromStatus", from).put("toStatus", to);
  }

  private ObjectNode confirmedPayload(String from, String to) {
    ObjectNode payload = transitionPayload(from, to).put("fixedAmount", new BigDecimal("25.30"));
    payload
        .putArray("lines")
        .addObject()
        .put("productId", UUID.randomUUID().toString())
        .put("quantity", 3);
    return payload;
  }
}
