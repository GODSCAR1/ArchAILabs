package com.codeja.master_acdc.ordering.infrastructure.adapters.out.readmodel;

import com.codeja.master_acdc.ordering.application.port.OrderSupportDetail;
import com.codeja.master_acdc.ordering.domain.model.OrderStatus;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import org.bson.Document;

/** Traduce el documento proyectado; no inventa pasos ni fechas que no estén guardados. */
final class OrderSupportViewMongoMapper {
  private static final Map<String, OrderStatus> LIFECYCLE =
      Map.of(
          "OrderPlaced", OrderStatus.PENDING,
          "OrderImported", OrderStatus.PENDING,
          "OrderPaymentStarted", OrderStatus.PAYING,
          "OrderPaymentAbandoned", OrderStatus.PENDING,
          "OrderConfirmed", OrderStatus.PAID,
          "OrderCancelled", OrderStatus.CANCELLED,
          "OrderRefunded", OrderStatus.REFUNDED,
          "OrderRejected", OrderStatus.REJECTED);

  private OrderSupportViewMongoMapper() {}

  static OrderSupportDetail detail(Document document) {
    List<OrderSupportDetail.Entry> entries = new ArrayList<>(enriched(document));
    entries.addAll(legacy(document, entries));
    return new OrderSupportDetail(
        document.get("_id", UUID.class),
        OrderStatus.valueOf(document.getString("status")),
        Boolean.TRUE.equals(document.getBoolean("snapshotComplete")),
        entries,
        Optional.ofNullable(document.get("checkout", Document.class))
            .map(OrderSupportViewMongoMapper::saga));
  }

  private static List<OrderSupportDetail.Entry> enriched(Document document) {
    List<Document> history = document.getList("eventHistory", Document.class);
    if (history == null) {
      return List.of();
    }
    var entries = new ArrayList<OrderSupportDetail.Entry>();
    for (int index = 0; index < history.size(); index++) {
      entries.add(entry(history.get(index), index));
    }
    return entries;
  }

  private static OrderSupportDetail.Entry entry(Document history, long sequence) {
    Document checkout = history.get("checkout", Document.class);
    return new OrderSupportDetail.Entry(
        history.get("eventId", UUID.class),
        history.getString("type"),
        time(history),
        Optional.ofNullable(history.get("aggregateVersion"))
            .map(value -> ((Number) value).intValue())
            .orElse(1),
        checkout == null ? 0 : ((Number) checkout.get("sagaVersion")).intValue(),
        checkout == null ? 0 : ((Number) checkout.get("stepIndex")).intValue(),
        checkout != null,
        sequence,
        Optional.ofNullable(checkout).map(OrderSupportViewMongoMapper::checkout),
        Optional.ofNullable(history.get("rejection", Document.class))
            .map(rejection -> new OrderSupportDetail.Rejection(rejection.getString("reason"))),
        null);
  }

  private static List<OrderSupportDetail.Entry> legacy(
      Document document, List<OrderSupportDetail.Entry> enriched) {
    List<Document> history = document.getList("history", Document.class);
    if (history == null) {
      return List.of();
    }
    var entries = new ArrayList<OrderSupportDetail.Entry>();
    long sequence = enriched.size();
    for (Document row : history) {
      String status = row.getString("status");
      Instant at = time(row);
      if (status == null || at == null || represented(enriched, status, at)) {
        continue;
      }
      entries.add(
          new OrderSupportDetail.Entry(
              null,
              null,
              at,
              0,
              0,
              0,
              false,
              sequence++,
              Optional.empty(),
              Optional.empty(),
              status));
    }
    return entries;
  }

  private static boolean represented(
      List<OrderSupportDetail.Entry> enriched, String status, Instant at) {
    return enriched.stream()
        .anyMatch(
            entry ->
                entry.legacyStatus() == null
                    && entry.occurredAt().equals(at)
                    && status.equals(lifecycleStatus(entry.type())));
  }

  private static String lifecycleStatus(String type) {
    if (type == null) {
      return null;
    }
    OrderStatus status = LIFECYCLE.get(type);
    return status == null ? null : status.name();
  }

  private static OrderSupportDetail.Checkout checkout(Document document) {
    return new OrderSupportDetail.Checkout(
        document.get("sagaId", UUID.class),
        ((Number) document.get("sagaVersion")).intValue(),
        ((Number) document.get("stepIndex")).intValue(),
        document.getString("step"),
        document.getString("state"),
        ((Number) document.get("retries")).intValue(),
        Optional.ofNullable(document.getString("reason")),
        Optional.ofNullable(document.getString("compensationStep")),
        Optional.ofNullable(document.getDate("deadline")).map(java.util.Date::toInstant));
  }

  private static OrderSupportDetail.Saga saga(Document document) {
    return new OrderSupportDetail.Saga(
        document.get("sagaId", UUID.class),
        ((Number) document.get("sagaVersion")).intValue(),
        document.getString("state"),
        ((Number) document.get("retries")).intValue(),
        Optional.ofNullable(document.getString("reason")),
        Optional.ofNullable(document.getString("compensationStep")),
        Optional.ofNullable(document.getDate("deadline")).map(java.util.Date::toInstant));
  }

  private static Instant time(Document document) {
    Object at = document.get("occurredAt");
    if (at == null) {
      at = document.get("at");
    }
    if (at instanceof java.util.Date date) {
      return date.toInstant();
    }
    if (at instanceof Instant instant) {
      return instant;
    }
    throw new IllegalArgumentException("Support history entry without a valid time");
  }
}
