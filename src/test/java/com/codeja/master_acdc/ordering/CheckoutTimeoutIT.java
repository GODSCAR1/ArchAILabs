package com.codeja.master_acdc.ordering;

import static org.assertj.core.api.Assertions.assertThat;

import com.codeja.master_acdc.ordering.domain.checkout.CheckoutFailure;
import com.codeja.master_acdc.ordering.domain.checkout.CheckoutFailureReason;
import com.codeja.master_acdc.ordering.domain.checkout.CheckoutProgress;
import com.codeja.master_acdc.ordering.domain.checkout.CheckoutState;
import com.codeja.master_acdc.ordering.domain.checkout.CompensationStep;
import com.codeja.master_acdc.ordering.domain.model.Order;
import com.codeja.master_acdc.ordering.domain.model.OrderLine;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;

class CheckoutTimeoutIT extends CheckoutTimeoutSupport {
  private static final UUID PRODUCT = UUID.fromString("11111111-1111-1111-1111-111111111111");
  private static final Instant AT = Instant.parse("2026-12-01T10:00:00Z");

  @Test
  @DisplayName("Reserva sin respuesta termina rechazada tras liberar")
  void should_reject_after_release_when_inventory_reply_is_missing() throws Exception {
    UUID sagaId = accepted(2);
    advanceToDeadline(sagaId);

    checkoutTimeoutJob.runOnce();

    assertThat(sagaState(sagaId)).isEqualTo("RELEASING_STOCK");
    assertThat(sagaReason(sagaId)).isEqualTo("INVENTORY_TIMEOUT");
    assertThat(orderStatus(orderId(sagaId))).isEqualTo("PENDING");
    assertThat(available(product)).isEqualTo(10);
    assertThat(commands(CheckoutKafka.INVENTORY_COMMANDS, sagaId)).isEqualTo(2);
    assertThat(commands(CheckoutKafka.PAYMENTS_COMMANDS, sagaId)).isZero();

    settleCheckout();

    assertThat(sagaState(sagaId)).isEqualTo("FAILED");
    assertThat(sagaReason(sagaId)).isEqualTo("INVENTORY_TIMEOUT");
    assertThat(orderStatus(orderId(sagaId))).isEqualTo("REJECTED");
    assertThat(available(product)).isEqualTo(10);
    assertThat(events(orderId(sagaId))).containsExactly("order.placed.v1", "order.rejected.v1");
  }

  @Test
  @DisplayName("Cobro incierto se anula antes de liberar y rechazar")
  void should_refund_before_release_when_capture_reply_is_missing() {
    UUID sagaId = capturing();
    advanceToDeadline(sagaId);

    checkoutTimeoutJob.runOnce();

    assertThat(sagaState(sagaId)).isEqualTo("REFUNDING_PAYMENT");
    assertThat(sagaReason(sagaId)).isEqualTo("PAYMENT_TIMEOUT");
    assertThat(orderStatus(orderId(sagaId))).isEqualTo("PENDING");
    assertThat(available(PRODUCT)).isEqualTo(8);
    assertThat(commands(CheckoutKafka.PAYMENTS_COMMANDS, sagaId)).isEqualTo(2);
    assertThat(commands(CheckoutKafka.INVENTORY_COMMANDS, sagaId))
        .as("aún no se libera antes de confirmar la anulación")
        .isEqualTo(1);

    sendReply(CheckoutKafka.paymentRefunded(sagaId), sagaId);
    settleCheckout();

    assertThat(sagaState(sagaId)).isEqualTo("FAILED");
    assertThat(sagaReason(sagaId)).isEqualTo("PAYMENT_TIMEOUT");
    assertThat(orderStatus(orderId(sagaId))).isEqualTo("REJECTED");
    assertThat(available(PRODUCT)).isEqualTo(10);
    assertThat(events(orderId(sagaId))).containsExactly("order.rejected.v1");
  }

  @Test
  @DisplayName("Cobro tardío durante la anulación mantiene la compensación pendiente")
  void should_keep_pending_refund_when_capture_reply_arrives_during_refund() {
    UUID sagaId = refunding();
    int version = sagaVersion(sagaId);
    int refunds = commands(CheckoutKafka.PAYMENTS_COMMANDS, sagaId);
    Instant deadline = deadline(sagaId);

    sendReply(CheckoutKafka.paymentCaptured(sagaId), sagaId);
    settleCheckout();

    assertThat(sagaState(sagaId)).isEqualTo("REFUNDING_PAYMENT");
    assertThat(sagaReason(sagaId)).isEqualTo("PAYMENT_TIMEOUT");
    assertThat(sagaVersion(sagaId)).isEqualTo(version);
    assertThat(deadline(sagaId)).isEqualTo(deadline);
    assertThat(commands(CheckoutKafka.PAYMENTS_COMMANDS, sagaId)).isEqualTo(refunds);
    assertThat(commands(CheckoutKafka.INVENTORY_COMMANDS, sagaId)).isEqualTo(1);
    assertThat(orderStatus(orderId(sagaId))).isEqualTo("PENDING");
    assertThat(available(PRODUCT)).isEqualTo(8);
  }

  @ParameterizedTest
  @EnumSource(AfterTimeout.class)
  @DisplayName("Cobro tardío después del timeout reitera la anulación")
  void should_reiterate_refund_when_capture_reply_arrives_after_timeout(AfterTimeout state) {
    UUID sagaId = capturing();
    replaceProgress(sagaId, progressFor(state));
    Instant deadline = deadlineOrNull(sagaId);
    int refunds = commands(CheckoutKafka.PAYMENTS_COMMANDS, sagaId);
    int rejections = events(orderId(sagaId)).size();

    sendReply(CheckoutKafka.paymentCaptured(sagaId), sagaId);
    settleCheckout();

    assertThat(sagaState(sagaId)).isEqualTo(state.name());
    assertThat(sagaReason(sagaId)).isEqualTo(state.reason().name());
    assertThat(commands(CheckoutKafka.PAYMENTS_COMMANDS, sagaId)).isEqualTo(refunds + 1);
    assertThat(events(orderId(sagaId))).hasSize(rejections);
    assertThat(orderStatus(orderId(sagaId))).isEqualTo("PENDING");
    assertThat(available(PRODUCT)).isEqualTo(8);
    assertThat(deadlineOrNull(sagaId)).isEqualTo(deadline);
  }

  private UUID reserving() {
    Order order = pendingOrder(List.of(new OrderLine(PRODUCT, 2)));
    stock(PRODUCT, 10);
    UUID sagaId = UUID.randomUUID();
    start(sagaId, order, "25.30");
    return sagaId;
  }

  private UUID capturing() {
    UUID sagaId = reserving();
    settleCheckout();
    assertThat(sagaState(sagaId)).isEqualTo("CAPTURING_PAYMENT");
    return sagaId;
  }

  private UUID refunding() {
    UUID sagaId = capturing();
    advanceToDeadline(sagaId);
    checkoutTimeoutJob.runOnce();
    assertThat(sagaState(sagaId)).isEqualTo("REFUNDING_PAYMENT");
    return sagaId;
  }

  private Instant deadlineOrNull(UUID sagaId) {
    return jdbc.queryForObject(
                "select deadline from checkout_saga where id = ?", java.sql.Timestamp.class, sagaId)
            == null
        ? null
        : deadline(sagaId);
  }

  private static CheckoutProgress progressFor(AfterTimeout state) {
    return switch (state) {
      case RELEASING_STOCK ->
          new CheckoutProgress(
              CheckoutState.RELEASING_STOCK,
              Optional.of(AT.plusSeconds(10)),
              0,
              CheckoutFailure.compensating(
                  CheckoutFailureReason.PAYMENT_TIMEOUT, CompensationStep.RELEASE_STOCK),
              true);
      case FAILED -> failed(CheckoutFailureReason.PAYMENT_TIMEOUT);
      case COMPENSATION_STUCK -> stuck();
    };
  }

  private enum AfterTimeout {
    RELEASING_STOCK(CheckoutFailureReason.PAYMENT_TIMEOUT),
    FAILED(CheckoutFailureReason.PAYMENT_TIMEOUT),
    COMPENSATION_STUCK(CheckoutFailureReason.PAYMENT_TIMEOUT);

    private final CheckoutFailureReason reason;

    AfterTimeout(CheckoutFailureReason reason) {
      this.reason = reason;
    }

    CheckoutFailureReason reason() {
      return reason;
    }
  }
}
