package com.codeja.master_acdc.ordering;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

class CheckoutProgressRecoveryIT extends CheckoutTimeoutSupport {

  @Test
  @DisplayName("Fallos y recuperación conservan cada paso y su motivo")
  void should_record_each_timeout_and_compensation_step_when_inventory_does_not_answer()
      throws Exception {
    UUID sagaId = accepted(2);
    advanceToDeadline(sagaId);
    checkoutTimeoutJob.runOnce();
    settleCheckout();

    assertThat(sagaState(sagaId)).isEqualTo("FAILED");
    assertThat(steps(sagaId))
        .containsExactly(
            "CHECKOUT_STARTED", "INVENTORY_TIMEOUT", "RELEASE_STARTED", "STOCK_RELEASED");
    assertThat(reasons(sagaId))
        .filteredOn(reason -> reason != null)
        .containsOnly("INVENTORY_TIMEOUT");
    assertThat(progressRows(sagaId))
        .extracting(ProgressRow::sagaVersion)
        .containsExactly(1, 2, 2, 3);
    assertThat(events(orderId(sagaId))).containsExactly("order.placed.v1", "order.rejected.v1");
  }

  @Test
  @DisplayName("Fallos y recuperación conservan cada paso y su motivo")
  void should_record_retries_and_stuck_state_when_refund_never_answers() throws Exception {
    UUID sagaId = accepted(2);
    settleCheckout();

    for (int attempt = 0; attempt < 5; attempt++) {
      advanceToDeadline(sagaId);
      checkoutTimeoutJob.runOnce();
    }

    assertThat(sagaState(sagaId)).isEqualTo("COMPENSATION_STUCK");
    assertThat(steps(sagaId))
        .containsExactly(
            "CHECKOUT_STARTED",
            "STOCK_RESERVED",
            "PAYMENT_TIMEOUT",
            "REFUND_STARTED",
            "COMPENSATION_RETRIED",
            "COMPENSATION_RETRIED",
            "COMPENSATION_RETRIED",
            "COMPENSATION_STUCK");
    assertThat(reasons(sagaId))
        .filteredOn(reason -> reason != null)
        .containsOnly("PAYMENT_TIMEOUT");
    assertThat(orderStatus(orderId(sagaId))).isEqualTo("PENDING");

    sendReply(CheckoutKafka.paymentRefunded(sagaId), sagaId);
    settleCheckout();

    assertThat(sagaState(sagaId)).isEqualTo("FAILED");
    assertThat(steps(sagaId)).endsWith("PAYMENT_REFUNDED", "RELEASE_STARTED", "STOCK_RELEASED");
    assertThat(sagaReason(sagaId)).isEqualTo("PAYMENT_TIMEOUT");
    assertThat(orderStatus(orderId(sagaId))).isEqualTo("REJECTED");
    assertThat(available(product)).isEqualTo(10);
  }

  private List<String> steps(UUID sagaId) {
    return progressRows(orderId(sagaId)).stream().map(ProgressRow::step).toList();
  }

  private List<String> reasons(UUID orderId) {
    return progressRows(orderId).stream()
        .map(
            row ->
                row.message().path("payload").path("reason").isMissingNode()
                    ? null
                    : row.message().path("payload").path("reason").asText())
        .toList();
  }
}
