package com.codeja.master_acdc.ordering.infrastructure.adapters.out.readmodel;

import static org.assertj.core.api.Assertions.assertThat;

import com.codeja.master_acdc.IntegrationTest;
import com.codeja.master_acdc.ordering.application.port.OrderProjectionEvent;
import com.codeja.master_acdc.ordering.domain.model.OrderStatus;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.bson.Document;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.data.mongodb.core.MongoTemplate;

abstract class OrderProjectorSupport extends IntegrationTest {
  static final Instant AT = Instant.parse("2026-12-01T10:00:00Z");
  final UUID order = UUID.randomUUID();
  final UUID customer = UUID.randomUUID();
  final UUID product = UUID.randomUUID();
  @Autowired MongoTemplate mongo;

  abstract void project(OrderProjectionEvent event);

  abstract String collection();

  @Test
  @DisplayName("Secuencia normal completa ambas vistas")
  void should_complete_snapshot_and_history_when_normal_events_arrive() {
    project(placed());
    project(transition(2, OrderStatus.PAYING));
    project(transition(3, OrderStatus.PAID));
    assertComplete(OrderStatus.PAID, 3);
    assertHistory(3);
  }

  @Test
  @DisplayName("Evento duplicado no altera la vista")
  void should_preserve_document_when_event_is_duplicated() {
    project(placed());
    project(transition(3, OrderStatus.PAID));
    var before = document();
    project(transition(3, OrderStatus.PAID));
    project(placed());
    assertThat(document()).isEqualTo(before);
  }

  @Test
  @DisplayName("Confirmación anterior al inicio de pago no retrocede")
  void should_keep_paid_version_when_payment_start_arrives_late() {
    project(placed());
    project(transition(3, OrderStatus.PAID));
    project(transition(2, OrderStatus.PAYING));
    assertComplete(OrderStatus.PAID, 3);
    assertHistory(3);
  }

  @Test
  @DisplayName("Confirmación anterior a creación completa el pedido")
  void should_complete_old_snapshot_without_regression_when_creation_arrives_after_confirmation() {
    project(transition(3, OrderStatus.PAID));
    assertThat(document().getBoolean("snapshotComplete")).isFalse();
    project(placed());
    assertComplete(OrderStatus.PAID, 3);
    assertHistory(2);
    var before = document();
    project(placed());
    assertThat(document()).isEqualTo(before);
  }

  @Test
  @DisplayName("Pago abandonado conserva ambas transiciones")
  void should_preserve_history_when_payment_is_abandoned() {
    project(placed());
    project(transition(2, OrderStatus.PAYING));
    project(transition(3, OrderStatus.PENDING));
    assertComplete(OrderStatus.PENDING, 3);
    assertHistory(3);
  }

  @Test
  void should_preserve_imported_snapshot_when_transition_follows_repeated_import() {
    project(imported());
    var before = document();
    project(imported());
    assertThat(document()).isEqualTo(before).containsEntry("version", 1);
    project(transition(2, OrderStatus.CANCELLED));
    assertThat(document())
        .containsEntry("snapshotComplete", true)
        .containsEntry("customerId", customer)
        .containsEntry("status", "CANCELLED")
        .containsEntry("version", 2)
        .containsEntry("placedAt", null);
    assertHistory(2);
  }

  @Test
  void should_complete_import_without_regression_when_cancellation_arrives_first() {
    project(transition(2, OrderStatus.CANCELLED));
    var imported = imported();
    project(imported);
    var before = document();
    project(imported);
    assertThat(document())
        .isEqualTo(before)
        .containsEntry("snapshotComplete", true)
        .containsEntry("status", "CANCELLED")
        .containsEntry("version", 2)
        .containsEntry("customerName", null)
        .containsEntry("placedAt", null);
    assertHistory(2);
    if ("order_details".equals(collection())) {
      assertThat(document().getBoolean("imported")).isTrue();
      assertThat(document().getList("lines", Document.class).getFirst())
          .containsEntry("quantity", 3)
          .containsEntry("productName", null);
    } else {
      assertThat(document()).containsEntry("lineCount", 1L).containsEntry("totalUnits", 3L);
    }
  }

  private OrderProjectionEvent imported() {
    return new OrderProjectionEvent(
        new OrderProjectionEvent.Header("order.imported.v1", order, 1, AT),
        OrderStatus.PENDING,
        Optional.of(
            new OrderProjectionEvent.Snapshot(
                customer,
                null,
                null,
                List.of(new OrderProjectionEvent.Line(product, 3, null)),
                true)),
        Optional.empty());
  }

  OrderProjectionEvent placed() {
    return new OrderProjectionEvent(
        new OrderProjectionEvent.Header("order.placed.v1", order, 1, AT),
        OrderStatus.PENDING,
        Optional.of(
            new OrderProjectionEvent.Snapshot(
                customer,
                "Ana",
                AT,
                List.of(new OrderProjectionEvent.Line(product, 3, "Producto")),
                false)),
        Optional.empty());
  }

  OrderProjectionEvent transition(int version, OrderStatus status) {
    String type =
        switch (status) {
          case PAYING -> "order.payment-started.v1";
          case PAID -> "order.confirmed.v1";
          case PENDING -> "order.payment-abandoned.v1";
          case CANCELLED -> "order.cancelled.v1";
          case REFUNDED -> "order.refunded.v1";
          case REJECTED -> "order.rejected.v1";
          case SHIPPED -> throw new IllegalArgumentException("No shipped event");
        };
    return new OrderProjectionEvent(
        new OrderProjectionEvent.Header(type, order, version, AT.plusSeconds(version)),
        status,
        Optional.empty(),
        Optional.empty());
  }

  Document document() {
    var document = mongo.findById(order, Document.class, collection());
    assertThat(document).isNotNull();
    return document;
  }

  void assertComplete(OrderStatus status, int version) {
    var document = document();
    assertThat(document)
        .containsEntry("snapshotComplete", true)
        .containsEntry("status", status.name())
        .containsEntry("version", version)
        .containsEntry("customerName", "Ana")
        .containsEntry("customerId", customer)
        .containsEntry("placedAt", java.util.Date.from(AT));
    if ("order_details".equals(collection())) {
      assertThat(document.getList("lines", Document.class)).hasSize(1);
      assertThat(document.getList("lines", Document.class).getFirst())
          .containsEntry("productId", product)
          .containsEntry("quantity", 3)
          .containsEntry("productName", "Producto");
    } else {
      assertThat(document).containsEntry("lineCount", 1L).containsEntry("totalUnits", 3L);
    }
  }

  void assertHistory(int size) {
    if ("order_details".equals(collection())) {
      var history = document().getList("history", Document.class);
      assertThat(history).hasSize(size).doesNotHaveDuplicates();
      assertThat(history.stream().map(h -> h.getDate("at").toInstant()))
          .contains(AT)
          .allMatch(at -> !at.isBefore(AT));
    }
  }
}
