package com.codeja.master_acdc.ordering.infrastructure.adapters.out.readmodel;

import com.codeja.master_acdc.ordering.application.port.OrderProjectionEvent;
import java.util.Date;
import org.bson.Document;
import org.springframework.data.mongodb.core.query.Update;

final class OrderProjectionMongoMapper {
  private OrderProjectionMongoMapper() {}

  static Update summarySnapshot(OrderProjectionEvent.Snapshot snapshot) {
    return commonSnapshot(snapshot)
        .set("lineCount", (long) snapshot.lines().size())
        .set(
            "totalUnits",
            snapshot.lines().stream().mapToLong(OrderProjectionEvent.Line::quantity).sum());
  }

  static Update detailSnapshot(OrderProjectionEvent.Snapshot snapshot) {
    return commonSnapshot(snapshot)
        .set("imported", snapshot.imported())
        .set("lines", snapshot.lines().stream().map(OrderProjectionMongoMapper::line).toList());
  }

  private static Update commonSnapshot(OrderProjectionEvent.Snapshot snapshot) {
    return new Update()
        .set("customerId", snapshot.customerId())
        .set("customerName", snapshot.customerName())
        .set("placedAt", snapshot.placedAt())
        .set("snapshotComplete", true);
  }

  private static Document line(OrderProjectionEvent.Line line) {
    return new Document("productId", line.productId())
        .append("quantity", line.quantity())
        .append("productName", line.productName());
  }

  static Document history(OrderProjectionEvent event) {
    return new Document("status", event.status().name())
        .append("at", Date.from(event.header().occurredAt()));
  }
}
