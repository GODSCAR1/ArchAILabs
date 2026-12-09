package com.codeja.master_acdc.ordering.domain.checkout;

import static com.codeja.master_acdc.ordering.domain.checkout.CheckoutSagaFixture.DATA;
import static com.codeja.master_acdc.ordering.domain.checkout.CheckoutSagaFixture.NOW;
import static com.codeja.master_acdc.ordering.domain.checkout.CheckoutSagaFixture.ORDER_ID;
import static com.codeja.master_acdc.ordering.domain.checkout.CheckoutSagaFixture.SAGA_ID;
import static com.codeja.master_acdc.ordering.domain.checkout.CheckoutSagaFixture.inState;
import static com.codeja.master_acdc.ordering.domain.checkout.CheckoutSagaFixture.progress;
import static org.assertj.core.api.Assertions.assertThat;

import com.codeja.master_acdc.ordering.domain.checkout.CheckoutReply.StockReserved;
import java.time.Duration;
import java.time.Instant;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;

class CheckoutSagaTimeoutTest {
  private static final CheckoutPolicy CUSTOM_POLICY =
      new CheckoutPolicy(
          Duration.ofSeconds(3),
          Duration.ofSeconds(7),
          Duration.ofSeconds(11),
          Duration.ofSeconds(13),
          Duration.ofSeconds(17));

  @ParameterizedTest
  @EnumSource(
      value = CheckoutState.class,
      names = {"RESERVING_STOCK", "CAPTURING_PAYMENT", "REFUNDING_PAYMENT", "RELEASING_STOCK"})
  @DisplayName("Timeout anticipado no actúa")
  void should_ignore_timeout_when_before_deadline(CheckoutState state) {
    CheckoutSaga saga = inState(state);
    Instant deadline = saga.deadline().orElseThrow();
    CheckoutSnapshot before = saga.snapshot();

    saga.on(new CheckoutTimeout(SAGA_ID), deadline.minusNanos(1));

    assertThat(saga.snapshot()).isEqualTo(before);
    assertThat(saga.pullCommands()).isEmpty();
  }

  @Test
  @DisplayName("Timeout de inventario")
  void should_release_stock_when_reservation_deadline_is_reached_exactly() {
    CheckoutSaga saga = CheckoutSaga.place(DATA, CUSTOM_POLICY, NOW);
    saga.pullCommands();
    Instant deadline = saga.deadline().orElseThrow();

    saga.on(new CheckoutTimeout(SAGA_ID), deadline);

    assertThat(saga.state()).isEqualTo(CheckoutState.RELEASING_STOCK);
    assertThat(saga.deadline()).contains(deadline.plus(CUSTOM_POLICY.releaseTimeout()));
    assertThat(saga.pullCommands())
        .containsExactly(new CheckoutCommand.ReleaseStock(SAGA_ID, ORDER_ID));
  }

  @Test
  @DisplayName("Timeout de pagos con cobro realizado")
  void should_refund_payment_when_payment_deadline_is_exceeded_by_one_nanosecond() {
    CheckoutSaga saga = customCapturing();
    saga.pullCommands();
    Instant deadline = saga.deadline().orElseThrow();

    saga.on(new CheckoutTimeout(SAGA_ID), deadline.plusNanos(1));

    assertThat(saga.state()).isEqualTo(CheckoutState.REFUNDING_PAYMENT);
    assertThat(saga.deadline()).contains(deadline.plusNanos(1).plus(CUSTOM_POLICY.refundTimeout()));
    assertThat(saga.pullCommands())
        .containsExactly(new CheckoutCommand.RefundPayment(SAGA_ID, ORDER_ID));
  }

  @Test
  @DisplayName("Reintento de anulación de cobro")
  void should_retry_refund_when_custom_refund_deadline_is_reached_exactly() {
    CheckoutSaga saga = customRefunding(1);
    Instant deadline = saga.deadline().orElseThrow();

    saga.on(new CheckoutTimeout(SAGA_ID), deadline);

    assertThat(saga.retries()).isEqualTo(2);
    assertThat(saga.deadline()).contains(deadline.plus(CUSTOM_POLICY.refundTimeout()));
    assertThat(saga.pullCommands())
        .containsExactly(new CheckoutCommand.RefundPayment(SAGA_ID, ORDER_ID));
  }

  @Test
  @DisplayName("Anulación de cobro agota reintentos")
  void should_get_stuck_when_custom_refund_deadline_expires_after_three_retries() {
    CheckoutSaga saga = customRefunding(3);
    Instant deadline = saga.deadline().orElseThrow();

    saga.on(new CheckoutTimeout(SAGA_ID), deadline);

    assertThat(saga.state()).isEqualTo(CheckoutState.COMPENSATION_STUCK);
    assertThat(saga.deadline()).isEmpty();
    assertThat(saga.pullCommands())
        .containsExactly(
            new CheckoutCommand.AlertCompensationStuck(SAGA_ID, CompensationStep.REFUND_PAYMENT));
  }

  @Test
  @DisplayName("Reintento de liberación de stock")
  void should_retry_release_when_custom_release_deadline_is_reached_exactly() {
    CheckoutSaga saga = customReleasing(2);
    Instant deadline = saga.deadline().orElseThrow();

    saga.on(new CheckoutTimeout(SAGA_ID), deadline);

    assertThat(saga.retries()).isEqualTo(3);
    assertThat(saga.deadline()).contains(deadline.plus(CUSTOM_POLICY.releaseTimeout()));
    assertThat(saga.pullCommands())
        .containsExactly(new CheckoutCommand.ReleaseStock(SAGA_ID, ORDER_ID));
  }

  @Test
  @DisplayName("Liberación de stock agota reintentos")
  void should_get_stuck_when_custom_release_deadline_expires_after_three_retries() {
    CheckoutSaga saga = customReleasing(3);
    Instant deadline = saga.deadline().orElseThrow();

    saga.on(new CheckoutTimeout(SAGA_ID), deadline);

    assertThat(saga.state()).isEqualTo(CheckoutState.COMPENSATION_STUCK);
    assertThat(saga.deadline()).isEmpty();
    assertThat(saga.pullCommands())
        .containsExactly(
            new CheckoutCommand.AlertCompensationStuck(SAGA_ID, CompensationStep.RELEASE_STOCK));
  }

  @Test
  @DisplayName("Timeout repetido no consume otro intento")
  void should_not_consume_another_attempt_when_inventory_timeout_is_repeated() {
    CheckoutSaga saga = CheckoutSaga.place(DATA, CUSTOM_POLICY, NOW);
    saga.pullCommands();
    Instant deadline = saga.deadline().orElseThrow();
    saga.on(new CheckoutTimeout(SAGA_ID), deadline);
    saga.pullCommands();
    CheckoutSnapshot afterFirstTimeout = saga.snapshot();

    saga.on(new CheckoutTimeout(SAGA_ID), deadline);

    assertThat(saga.snapshot()).isEqualTo(afterFirstTimeout);
    assertThat(saga.pullCommands()).isEmpty();
  }

  @Test
  @DisplayName("Timeout repetido no consume otro intento")
  void should_not_consume_another_attempt_when_refund_timeout_is_repeated() {
    CheckoutSaga saga = customRefunding(0);
    Instant deadline = saga.deadline().orElseThrow();
    saga.on(new CheckoutTimeout(SAGA_ID), deadline);
    saga.pullCommands();
    CheckoutSnapshot afterFirstTimeout = saga.snapshot();

    saga.on(new CheckoutTimeout(SAGA_ID), deadline);

    assertThat(saga.snapshot()).isEqualTo(afterFirstTimeout);
    assertThat(saga.pullCommands()).isEmpty();
  }

  private static CheckoutSaga customCapturing() {
    CheckoutSaga saga = CheckoutSaga.place(DATA, CUSTOM_POLICY, NOW);
    saga.pullCommands();
    saga.on(new StockReserved(SAGA_ID), NOW);
    return saga;
  }

  private static CheckoutSaga customRefunding(int retries) {
    return CheckoutSaga.restore(
        new CheckoutSnapshot(
            DATA,
            CUSTOM_POLICY,
            progress(
                CheckoutState.REFUNDING_PAYMENT,
                NOW.plus(CUSTOM_POLICY.refundTimeout()),
                retries,
                CheckoutFailure.compensating(
                    CheckoutFailureReason.PAYMENT_TIMEOUT, CompensationStep.REFUND_PAYMENT),
                true)));
  }

  private static CheckoutSaga customReleasing(int retries) {
    return CheckoutSaga.restore(
        new CheckoutSnapshot(
            DATA,
            CUSTOM_POLICY,
            progress(
                CheckoutState.RELEASING_STOCK,
                NOW.plus(CUSTOM_POLICY.releaseTimeout()),
                retries,
                CheckoutFailure.compensating(
                    CheckoutFailureReason.INVENTORY_TIMEOUT, CompensationStep.RELEASE_STOCK),
                false)));
  }
}
