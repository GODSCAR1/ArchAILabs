package com.codeja.master_acdc.ordering.domain.checkout;

import static com.codeja.master_acdc.ordering.domain.checkout.CheckoutSagaFixture.NOW;
import static com.codeja.master_acdc.ordering.domain.checkout.CheckoutSagaFixture.ORDER_ID;
import static com.codeja.master_acdc.ordering.domain.checkout.CheckoutSagaFixture.REFUND_TIMEOUT;
import static com.codeja.master_acdc.ordering.domain.checkout.CheckoutSagaFixture.RELEASE_TIMEOUT;
import static com.codeja.master_acdc.ordering.domain.checkout.CheckoutSagaFixture.SAGA_ID;
import static com.codeja.master_acdc.ordering.domain.checkout.CheckoutSagaFixture.refunding;
import static com.codeja.master_acdc.ordering.domain.checkout.CheckoutSagaFixture.releasing;
import static com.codeja.master_acdc.ordering.domain.checkout.CheckoutSagaFixture.stuck;
import static org.assertj.core.api.Assertions.assertThat;

import com.codeja.master_acdc.ordering.domain.checkout.CheckoutReply.PaymentRefunded;
import com.codeja.master_acdc.ordering.domain.checkout.CheckoutReply.StockReleased;
import java.time.Instant;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

class CheckoutSagaCompensationTest {

  @ParameterizedTest
  @ValueSource(ints = {0, 1, 2})
  @DisplayName("Reintento de anulación de cobro")
  void should_retry_refund_when_refund_deadline_expires(int retries) {
    CheckoutSaga saga = refunding(retries);
    Instant deadline = saga.deadline().orElseThrow();
    saga.pullCommands();

    saga.on(new CheckoutTimeout(SAGA_ID), deadline);

    assertThat(saga.state()).isEqualTo(CheckoutState.REFUNDING_PAYMENT);
    assertThat(saga.retries()).isEqualTo(retries + 1);
    assertThat(saga.deadline()).contains(deadline.plus(REFUND_TIMEOUT));
    assertThat(saga.reason()).contains(CheckoutFailureReason.PAYMENT_TIMEOUT);
    assertThat(saga.pullCommands())
        .containsExactly(new CheckoutCommand.RefundPayment(SAGA_ID, ORDER_ID));
  }

  @ParameterizedTest
  @ValueSource(ints = {0, 1, 2})
  @DisplayName("Reintento de liberación de stock")
  void should_retry_release_when_release_deadline_expires(int retries) {
    CheckoutSaga saga = releasing(CheckoutFailureReason.INVENTORY_TIMEOUT, false, retries);
    Instant deadline = saga.deadline().orElseThrow();
    saga.pullCommands();

    saga.on(new CheckoutTimeout(SAGA_ID), deadline);

    assertThat(saga.state()).isEqualTo(CheckoutState.RELEASING_STOCK);
    assertThat(saga.retries()).isEqualTo(retries + 1);
    assertThat(saga.deadline()).contains(deadline.plus(RELEASE_TIMEOUT));
    assertThat(saga.pullCommands())
        .containsExactly(new CheckoutCommand.ReleaseStock(SAGA_ID, ORDER_ID));
  }

  @Test
  @DisplayName("Presupuesto independiente al cambiar de compensación")
  void should_reset_budget_when_compensation_step_changes() {
    CheckoutSaga saga = refunding(3);
    saga.pullCommands();
    Instant at = NOW.plus(REFUND_TIMEOUT);

    saga.on(new PaymentRefunded(SAGA_ID), at);

    assertThat(saga.state()).isEqualTo(CheckoutState.RELEASING_STOCK);
    assertThat(saga.retries()).isZero();
    assertThat(saga.deadline()).contains(at.plus(RELEASE_TIMEOUT));
    assertThat(saga.reason()).contains(CheckoutFailureReason.PAYMENT_TIMEOUT);
    assertThat(saga.pullCommands())
        .containsExactly(new CheckoutCommand.ReleaseStock(SAGA_ID, ORDER_ID));
  }

  @Test
  @DisplayName("Anulación de cobro agota reintentos")
  void should_get_stuck_when_refund_retries_are_exhausted() {
    CheckoutSaga saga = refunding(3);
    Instant deadline = saga.deadline().orElseThrow();
    saga.pullCommands();

    saga.on(new CheckoutTimeout(SAGA_ID), deadline);

    assertThat(saga.state()).isEqualTo(CheckoutState.COMPENSATION_STUCK);
    assertThat(saga.deadline()).isEmpty();
    assertThat(saga.retries()).isEqualTo(3);
    assertThat(saga.reason()).contains(CheckoutFailureReason.PAYMENT_TIMEOUT);
    assertThat(saga.compensationStep()).contains(CompensationStep.REFUND_PAYMENT);
    assertThat(saga.pullCommands())
        .containsExactly(
            new CheckoutCommand.AlertCompensationStuck(SAGA_ID, CompensationStep.REFUND_PAYMENT));
  }

  @Test
  @DisplayName("Liberación de stock agota reintentos")
  void should_get_stuck_when_release_retries_are_exhausted() {
    CheckoutSaga saga = releasing(CheckoutFailureReason.INVENTORY_TIMEOUT, false, 3);
    Instant deadline = saga.deadline().orElseThrow();
    saga.pullCommands();

    saga.on(new CheckoutTimeout(SAGA_ID), deadline);

    assertThat(saga.state()).isEqualTo(CheckoutState.COMPENSATION_STUCK);
    assertThat(saga.deadline()).isEmpty();
    assertThat(saga.retries()).isEqualTo(3);
    assertThat(saga.reason()).contains(CheckoutFailureReason.INVENTORY_TIMEOUT);
    assertThat(saga.compensationStep()).contains(CompensationStep.RELEASE_STOCK);
    assertThat(saga.pullCommands())
        .containsExactly(
            new CheckoutCommand.AlertCompensationStuck(SAGA_ID, CompensationStep.RELEASE_STOCK));
  }

  @Test
  @DisplayName("Relanzamiento administrativo de anulación")
  void should_restart_refund_when_administratively_retried() {
    CheckoutSaga saga = stuck(CompensationStep.REFUND_PAYMENT, true);
    Instant at = NOW.plusSeconds(90);

    saga.on(new RetryCompensation(SAGA_ID), at);

    assertThat(saga.state()).isEqualTo(CheckoutState.REFUNDING_PAYMENT);
    assertThat(saga.retries()).isZero();
    assertThat(saga.deadline()).contains(at.plus(REFUND_TIMEOUT));
    assertThat(saga.reason()).contains(CheckoutFailureReason.PAYMENT_TIMEOUT);
    assertThat(saga.compensationStep()).contains(CompensationStep.REFUND_PAYMENT);
    assertThat(saga.pullCommands())
        .containsExactly(new CheckoutCommand.RefundPayment(SAGA_ID, ORDER_ID));
  }

  @Test
  @DisplayName("Relanzamiento administrativo de liberación")
  void should_restart_release_when_administratively_retried() {
    CheckoutSaga saga = stuck(CompensationStep.RELEASE_STOCK, false);
    Instant at = NOW.plusSeconds(90);

    saga.on(new RetryCompensation(SAGA_ID), at);

    assertThat(saga.state()).isEqualTo(CheckoutState.RELEASING_STOCK);
    assertThat(saga.retries()).isZero();
    assertThat(saga.deadline()).contains(at.plus(RELEASE_TIMEOUT));
    assertThat(saga.reason()).contains(CheckoutFailureReason.INVENTORY_TIMEOUT);
    assertThat(saga.compensationStep()).contains(CompensationStep.RELEASE_STOCK);
    assertThat(saga.pullCommands())
        .containsExactly(new CheckoutCommand.ReleaseStock(SAGA_ID, ORDER_ID));
  }

  @Test
  @DisplayName("Anulación confirmada mientras estaba atascada")
  void should_release_stock_when_refund_confirms_while_stuck() {
    CheckoutSaga saga = stuck(CompensationStep.REFUND_PAYMENT, true);
    Instant at = NOW.plusSeconds(120);

    saga.on(new PaymentRefunded(SAGA_ID), at);

    assertThat(saga.state()).isEqualTo(CheckoutState.RELEASING_STOCK);
    assertThat(saga.retries()).isZero();
    assertThat(saga.deadline()).contains(at.plus(RELEASE_TIMEOUT));
    assertThat(saga.reason()).contains(CheckoutFailureReason.PAYMENT_TIMEOUT);
    assertThat(saga.compensationStep()).contains(CompensationStep.RELEASE_STOCK);
    assertThat(saga.pullCommands())
        .containsExactly(new CheckoutCommand.ReleaseStock(SAGA_ID, ORDER_ID));
  }

  @Test
  @DisplayName("Liberación confirmada mientras estaba atascada")
  void should_reject_order_when_release_confirms_while_stuck() {
    CheckoutSaga saga = stuck(CompensationStep.RELEASE_STOCK, false);
    saga.pullCommands();

    saga.on(new StockReleased(SAGA_ID), NOW.plusSeconds(120));

    assertThat(saga.state()).isEqualTo(CheckoutState.FAILED);
    assertThat(saga.deadline()).isEmpty();
    assertThat(saga.reason()).contains(CheckoutFailureReason.INVENTORY_TIMEOUT);
    assertThat(saga.compensationStep()).isEmpty();
    assertThat(saga.pullCommands())
        .containsExactly(
            new CheckoutCommand.RejectOrder(
                SAGA_ID, ORDER_ID, CheckoutFailureReason.INVENTORY_TIMEOUT));
  }
}
