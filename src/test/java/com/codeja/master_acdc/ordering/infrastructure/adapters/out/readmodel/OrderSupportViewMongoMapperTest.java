package com.codeja.master_acdc.ordering.infrastructure.adapters.out.readmodel;

import static org.assertj.core.api.Assertions.assertThat;

import com.codeja.master_acdc.ordering.application.port.OrderSupportDetail;
import com.codeja.master_acdc.ordering.domain.model.OrderStatus;
import java.time.Instant;
import java.util.Date;
import java.util.List;
import java.util.UUID;
import org.bson.Document;
import org.junit.jupiter.api.Test;

class OrderSupportViewMongoMapperTest {
  private static final Instant AT = Instant.parse("2026-12-07T10:15:30Z");
  private final UUID order = UUID.randomUUID();

  @Test
  void should_keep_checkout_and_rejection_when_document_is_projected() {
    Document document = document(true);
    document.append(
        "eventHistory",
        List.of(
            new Document("eventId", UUID.randomUUID())
                .append("type", "OrderCheckoutProgressed")
                .append("occurredAt", Date.from(AT))
                .append("aggregateVersion", 1)
                .append("checkout", checkout(7, 0, "COMPENSATION_STUCK"))));

    OrderSupportDetail detail = OrderSupportViewMongoMapper.detail(document);

    assertThat(detail.status()).isEqualTo(OrderStatus.REJECTED);
    assertThat(detail.snapshotComplete()).isTrue();
    assertThat(detail.saga())
        .hasValueSatisfying(
            saga -> {
              assertThat(saga.sagaVersion()).isEqualTo(7);
              assertThat(saga.state()).isEqualTo("COMPENSATION_STUCK");
              assertThat(saga.reason()).contains("PAYMENT_TIMEOUT");
            });
    var entry = detail.history().getFirst();
    assertThat(entry.type()).isEqualTo("OrderCheckoutProgressed");
    assertThat(entry.progress()).isTrue();
    assertThat(entry.checkout())
        .hasValueSatisfying(
            checkout -> {
              assertThat(checkout.step()).isEqualTo("COMPENSATION_STUCK");
              assertThat(checkout.compensationStep()).contains("REFUND_PAYMENT");
            });
  }

  @Test
  void should_identify_legacy_entries_when_they_are_not_represented_by_identity() {
    Document document = document(true);
    document.append(
        "history",
        List.of(
            new Document("status", "PENDING").append("at", Date.from(AT.minusSeconds(60))),
            new Document("status", "REJECTED").append("at", Date.from(AT))));
    document.append(
        "eventHistory",
        List.of(
            new Document("eventId", UUID.randomUUID())
                .append("type", "OrderRejected")
                .append("occurredAt", Date.from(AT))
                .append("aggregateVersion", 2)));

    OrderSupportDetail detail = OrderSupportViewMongoMapper.detail(document);

    assertThat(detail.history())
        .filteredOn(entry -> entry.legacyStatus() != null)
        .singleElement()
        .satisfies(
            entry -> {
              assertThat(entry.legacyStatus()).isEqualTo("PENDING");
              assertThat(entry.eventId()).isNull();
              assertThat(entry.type()).isNull();
            });
    assertThat(detail.history())
        .filteredOn(entry -> entry.legacyStatus() == null)
        .singleElement()
        .satisfies(entry -> assertThat(entry.type()).isEqualTo("OrderRejected"));
  }

  @Test
  void should_keep_incomplete_view_when_snapshot_is_not_complete() {
    assertThat(OrderSupportViewMongoMapper.detail(document(false)).snapshotComplete()).isFalse();
  }

  private Document document(boolean complete) {
    return new Document("_id", order)
        .append("status", "REJECTED")
        .append("version", 2)
        .append("snapshotComplete", complete)
        .append("imported", false)
        .append("checkout", checkout(7, 0, "COMPENSATION_STUCK"));
  }

  private static Document checkout(int sagaVersion, int stepIndex, String state) {
    return new Document("sagaId", UUID.randomUUID())
        .append("sagaVersion", sagaVersion)
        .append("stepIndex", stepIndex)
        .append("step", state)
        .append("state", state)
        .append("retries", 3)
        .append("reason", "PAYMENT_TIMEOUT")
        .append("compensationStep", "REFUND_PAYMENT");
  }
}
