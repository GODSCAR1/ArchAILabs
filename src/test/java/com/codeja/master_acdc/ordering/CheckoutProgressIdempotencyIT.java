package com.codeja.master_acdc.ordering;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

class CheckoutProgressIdempotencyIT extends CheckoutTimeoutSupport {

  @Test
  @DisplayName("Duplicados y no ops no añaden progreso")
  void should_keep_history_when_replies_are_repeated_after_completion() throws Exception {
    UUID sagaId = accepted(2);
    settleCheckout();
    sendReply(CheckoutKafka.paymentCaptured(sagaId), sagaId);
    settleCheckout();
    List<String> before = steps(sagaId);
    int version = sagaVersion(sagaId);

    sendReply(CheckoutKafka.stockReserved(sagaId), sagaId);
    settleCheckout();
    sendReply(CheckoutKafka.paymentCaptured(sagaId), sagaId);
    settleCheckout();

    assertThat(steps(sagaId)).isEqualTo(before);
    assertThat(sagaVersion(sagaId)).isEqualTo(version);
    assertThat(sagaState(sagaId)).isEqualTo("COMPLETED");
    assertThat(progressRows(orderId(sagaId))).hasSize(before.size());
  }

  @Test
  @DisplayName("Cobro tardío conserva la anulación sin avance ficticio")
  void should_keep_cancellation_without_fictitious_step_when_late_capture_arrives()
      throws Exception {
    UUID sagaId = accepted(2);
    settleCheckout();
    for (int attempt = 0; attempt < 5; attempt++) {
      advanceToDeadline(sagaId);
      checkoutTimeoutJob.runOnce();
    }
    assertThat(sagaState(sagaId)).isEqualTo("COMPENSATION_STUCK");
    int refunds = commands(CheckoutKafka.PAYMENTS_COMMANDS, sagaId);
    List<String> before = steps(sagaId);

    sendReply(CheckoutKafka.paymentCaptured(sagaId), sagaId);
    settleCheckout();

    assertThat(sagaState(sagaId)).isEqualTo("COMPENSATION_STUCK");
    assertThat(steps(sagaId)).isEqualTo(before).doesNotContain("PAYMENT_CAPTURED");
    assertThat(commands(CheckoutKafka.PAYMENTS_COMMANDS, sagaId)).isEqualTo(refunds + 1);
    assertThat(orderStatus(orderId(sagaId))).isEqualTo("PENDING");
  }

  private List<String> steps(UUID sagaId) {
    return progressRows(orderId(sagaId)).stream().map(ProgressRow::step).toList();
  }
}
