package com.codeja.master_acdc.ordering.infrastructure.adapters.out.readmodel;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.Date;
import java.util.UUID;
import org.bson.Document;
import org.junit.jupiter.api.Test;

class OrderSupportMongoMapperTest {
  @Test
  void should_keep_exact_event_identity_when_mapping_history_twice() {
    var event =
        OrderSupportProjectionFixtures.progress(UUID.randomUUID(), 7, 1, "COMPENSATION_STUCK");
    var history = OrderSupportMongoMapper.history(event);
    assertThat(history)
        .isEqualTo(
            new Document("eventId", event.header().eventId())
                .append("type", "OrderCheckoutProgressed")
                .append("occurredAt", Date.from(event.header().occurredAt()))
                .append("aggregateVersion", 1)
                .append(
                    "checkout",
                    new Document("sagaId", OrderSupportProjectionFixtures.SAGA)
                        .append("sagaVersion", 7)
                        .append("stepIndex", 1)
                        .append("step", "COMPENSATION_STUCK")
                        .append("state", "COMPENSATION_STUCK")
                        .append("retries", 3)
                        .append("reason", "PAYMENT_TIMEOUT")
                        .append("compensationStep", "REFUND_PAYMENT")));
    assertThat(OrderSupportMongoMapper.history(event)).isEqualTo(history);
  }

  @Test
  void should_omit_stale_optional_fields_when_mapping_terminal_progress() {
    var event = OrderSupportProjectionFixtures.progress(UUID.randomUUID(), 9, 0, "COMPLETED");
    assertThat(OrderSupportMongoMapper.checkout(event.checkout().orElseThrow()))
        .containsEntry("state", "COMPLETED")
        .containsEntry("sagaVersion", 9)
        .doesNotContainKeys("reason", "compensationStep", "deadline");
  }

  @Test
  void should_preserve_event_deadline_when_mapping_active_compensation() {
    var event =
        OrderSupportProjectionFixtures.progress(UUID.randomUUID(), 8, 1, "REFUNDING_PAYMENT");
    assertThat(OrderSupportMongoMapper.checkout(event.checkout().orElseThrow()))
        .containsEntry("deadline", Date.from(OrderSupportProjectionFixtures.AT.plusSeconds(30)));
  }

  @Test
  void should_keep_rejection_metadata_when_mapping_lifecycle_history() {
    var event =
        OrderSupportProjectionFixtures.rejection(UUID.randomUUID(), 2, "INSUFFICIENT_STOCK");
    assertThat(OrderSupportMongoMapper.history(event))
        .isEqualTo(
            new Document("eventId", event.header().eventId())
                .append("type", "OrderRejected")
                .append("occurredAt", Date.from(event.header().occurredAt()))
                .append("aggregateVersion", 2)
                .append(
                    "rejection",
                    new Document("sagaId", OrderSupportProjectionFixtures.SAGA)
                        .append("reason", "INSUFFICIENT_STOCK")));
  }
}
