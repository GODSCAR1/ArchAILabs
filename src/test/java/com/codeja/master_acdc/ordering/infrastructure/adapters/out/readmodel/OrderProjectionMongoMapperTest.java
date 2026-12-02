package com.codeja.master_acdc.ordering.infrastructure.adapters.out.readmodel;

import static org.assertj.core.api.Assertions.assertThat;

import com.codeja.master_acdc.ordering.application.port.OrderProjectionEvent;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import org.bson.Document;
import org.junit.jupiter.api.Test;

class OrderProjectionMongoMapperTest {
  @Test
  void should_map_all_snapshot_fields_when_names_or_dates_are_absent() {
    UUID customer = UUID.randomUUID();
    UUID product = UUID.randomUUID();
    var snapshot =
        new OrderProjectionEvent.Snapshot(
            customer, null, null, List.of(new OrderProjectionEvent.Line(product, 2, null)), true);
    var summary =
        OrderProjectionMongoMapper.summarySnapshot(snapshot)
            .getUpdateObject()
            .get("$set", Document.class);
    assertThat(summary)
        .containsEntry("customerId", customer)
        .containsEntry("customerName", null)
        .containsEntry("placedAt", null)
        .containsEntry("snapshotComplete", true)
        .containsEntry("lineCount", 1L)
        .containsEntry("totalUnits", 2L);
    var detail =
        OrderProjectionMongoMapper.detailSnapshot(snapshot)
            .getUpdateObject()
            .get("$set", Document.class);
    assertThat(detail).containsEntry("imported", true).containsEntry("snapshotComplete", true);
    assertThat(detail.getList("lines", Document.class))
        .containsExactly(
            new Document("productId", product).append("quantity", 2).append("productName", null));
  }

  @Test
  void should_preserve_captured_time_and_empty_metrics_when_snapshot_has_no_lines() {
    var at = Instant.parse("2026-12-01T10:00:00Z");
    var snapshot =
        new OrderProjectionEvent.Snapshot(UUID.randomUUID(), "Ana", at, List.of(), false);
    var summary =
        OrderProjectionMongoMapper.summarySnapshot(snapshot)
            .getUpdateObject()
            .get("$set", Document.class);
    assertThat(summary)
        .containsEntry("customerName", "Ana")
        .containsEntry("placedAt", at)
        .containsEntry("lineCount", 0L)
        .containsEntry("totalUnits", 0L);
  }
}
