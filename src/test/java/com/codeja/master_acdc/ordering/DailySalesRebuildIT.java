package com.codeja.master_acdc.ordering;

import static org.assertj.core.api.Assertions.assertThat;

import com.codeja.master_acdc.ordering.application.port.OrderProjectionBatch;
import com.codeja.master_acdc.ordering.application.port.ProjectDailySales;
import java.math.BigDecimal;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.UUID;
import org.bson.Document;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.data.mongodb.core.query.Query;
import tools.jackson.databind.node.ObjectNode;

class DailySalesRebuildIT extends OrderProjectionTestSupport {
  private static final String NAME = "daily-sales";
  private static final String CONTRIBUTIONS = "daily_sales_contributions";
  private static final String DAYS = "daily_sales";

  @Autowired private ProjectDailySales dailySales;

  @Autowired
  @Qualifier("dailySalesProjectionBatch") private OrderProjectionBatch dailyBatch;

  @BeforeEach
  void seedDailySalesCheckpoint() {
    jdbc.update(
        """
        insert into projection_checkpoint (projection_name, last_event_id)
        values ('daily-sales', 0)
        """);
  }

  @Test
  @DisplayName("Pausa y reconstrucción conservan el resultado")
  void should_rebuild_same_totals_and_failures_when_projection_is_replayed_from_history() {
    seedHistory();
    process(NAME, dailySales::project, 100);
    long horizon = checkpoint(NAME);
    var days = mongo.findAll(Document.class, DAYS);
    var contributions = mongo.findAll(Document.class, CONTRIBUTIONS);
    var originalFailures = failures();
    assertInitialResult(days, originalFailures);

    pauseAndReset();
    dailyBatch.run();
    assertThat(checkpoint(NAME)).isZero();
    assertThat(mongo.getCollection(DAYS).countDocuments()).isZero();

    process(NAME, dailySales::project, 100);
    assertThat(checkpoint(NAME)).isEqualTo(horizon);
    assertThat(mongo.findAll(Document.class, DAYS)).containsExactlyElementsOf(days);
    assertThat(mongo.findAll(Document.class, CONTRIBUTIONS))
        .containsExactlyInAnyOrderElementsOf(contributions);
    assertThat(failures()).isEqualTo(originalFailures);
    assertThat(checkpoint("order-summaries")).isZero();
    assertThat(checkpoint("order-details")).isZero();
  }

  private void seedHistory() {
    var first = UUID.randomUUID();
    var missing = UUID.randomUUID();
    var outOfOrder = UUID.randomUUID();
    append("order.confirmed.v1", first, 3, "2026-12-01T10:00:00Z", new BigDecimal("19.95"));
    append("order.confirmed.v1", first, 3, "2026-12-01T10:00:00Z", new BigDecimal("19.95"));
    append("order.confirmed.v1", missing, 3, "2026-12-01T10:30:00Z", null);
    append("order.refunded.v1", outOfOrder, 4, "2026-12-01T12:00:00Z", null);
    append("order.confirmed.v1", outOfOrder, 3, "2026-12-01T11:00:00Z", new BigDecimal("5.00"));
  }

  private void assertInitialResult(java.util.List<Document> days, java.util.List<String> failures) {
    assertThat(days).hasSize(1);
    assertThat(((org.bson.types.Decimal128) days.getFirst().get("totalAmount")).bigDecimalValue())
        .isEqualByComparingTo("24.95");
    assertThat(failures).containsExactly("missing-confirmed-amount");
  }

  private void pauseAndReset() {
    projectionControl.setEnabled(false);
    projectionControl.pauseAndRun(
        () -> {
          mongo.remove(new Query(), CONTRIBUTIONS);
          mongo.remove(new Query(), DAYS);
          jdbc.update(
              "update projection_checkpoint set last_event_id = 0 where projection_name = ?", NAME);
        });
  }

  private java.util.List<String> failures() {
    return jdbc.queryForList(
        "select error from projection_failure where projection_name = ?", String.class, NAME);
  }

  private void append(
      String type, UUID order, int version, String occurredAt, BigDecimal fixedAmount) {
    ObjectNode payload =
        JSON.createObjectNode()
            .put("type", type)
            .put("orderId", order.toString())
            .put("aggregateVersion", version)
            .put("occurredAt", occurredAt);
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
        Timestamp.from(Instant.parse(occurredAt)));
  }
}
