package com.codeja.master_acdc.ordering;

import static org.mockito.Mockito.doReturn;

import com.codeja.master_acdc.ordering.application.port.HandleCheckoutTimeoutUseCase;
import com.codeja.master_acdc.ordering.domain.checkout.CheckoutData;
import com.codeja.master_acdc.ordering.domain.checkout.CheckoutFailure;
import com.codeja.master_acdc.ordering.domain.checkout.CheckoutFailureReason;
import com.codeja.master_acdc.ordering.domain.checkout.CheckoutPolicy;
import com.codeja.master_acdc.ordering.domain.checkout.CheckoutProgress;
import com.codeja.master_acdc.ordering.domain.checkout.CheckoutSaga;
import com.codeja.master_acdc.ordering.domain.checkout.CheckoutSnapshot;
import com.codeja.master_acdc.ordering.domain.checkout.CheckoutState;
import com.codeja.master_acdc.ordering.domain.checkout.CompensationStep;
import com.codeja.master_acdc.ordering.domain.checkout.StoredCheckoutSaga;
import com.codeja.master_acdc.ordering.domain.model.OrderLine;
import com.codeja.master_acdc.ordering.infrastructure.adapters.in.scheduler.CheckoutTimeoutJob;
import java.math.BigDecimal;
import java.sql.Timestamp;
import java.time.Duration;
import java.time.Instant;
import java.util.Currency;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.transaction.PlatformTransactionManager;

/** Base de los IT de vencimientos: reloj adelantado, job directo y SAGAs con plazo explícito. */
abstract class CheckoutTimeoutSupport extends CheckoutHttpSupport {
  static final Currency EUR = Currency.getInstance("EUR");
  static final BigDecimal TOTAL = new BigDecimal("25.30");
  static final CheckoutPolicy POLICY =
      new CheckoutPolicy(
          Duration.ofSeconds(10),
          Duration.ofSeconds(30),
          Duration.ofSeconds(30),
          Duration.ofSeconds(10),
          Duration.ofSeconds(30));

  @Autowired protected HandleCheckoutTimeoutUseCase checkoutTimeouts;
  @Autowired protected CheckoutTimeoutJob checkoutTimeoutJob;
  @Autowired protected PlatformTransactionManager manager;

  protected void advanceClockTo(Instant instant) {
    doReturn(instant).when(spiedClock).instant();
  }

  protected Instant deadline(UUID sagaId) {
    return jdbc.queryForObject(
            "select deadline from checkout_saga where id = ?", Timestamp.class, sagaId)
        .toInstant();
  }

  protected Instant advanceToDeadline(UUID sagaId) {
    Instant deadline = deadline(sagaId);
    advanceClockTo(deadline);
    return deadline;
  }

  protected UUID orderId(UUID sagaId) {
    return jdbc.queryForObject(
        "select order_id from checkout_saga where id = ?", UUID.class, sagaId);
  }

  protected UUID stagedSaga(UUID sagaId, UUID orderId, CheckoutProgress progress) {
    spiedCheckoutSagas.save(saga(sagaId, orderId, progress), 0);
    return sagaId;
  }

  protected void replaceProgress(UUID sagaId, CheckoutProgress progress) {
    StoredCheckoutSaga stored = spiedCheckoutSagas.load(sagaId).orElseThrow();
    CheckoutSnapshot snapshot = stored.saga().snapshot();
    spiedCheckoutSagas.save(
        CheckoutSaga.restore(new CheckoutSnapshot(snapshot.data(), snapshot.policy(), progress)),
        stored.version());
  }

  protected static CheckoutProgress reserving(Instant deadline) {
    return new CheckoutProgress(
        CheckoutState.RESERVING_STOCK, Optional.of(deadline), 0, CheckoutFailure.none(), false);
  }

  protected static CheckoutProgress capturing(Instant deadline) {
    return new CheckoutProgress(
        CheckoutState.CAPTURING_PAYMENT, Optional.of(deadline), 0, CheckoutFailure.none(), true);
  }

  protected static CheckoutProgress issuing(Instant deadline) {
    return new CheckoutProgress(
        CheckoutState.ISSUING_INVOICE, Optional.of(deadline), 0, CheckoutFailure.none(), true);
  }

  protected static CheckoutProgress refunding(Instant deadline, int retries) {
    return new CheckoutProgress(
        CheckoutState.REFUNDING_PAYMENT,
        Optional.of(deadline),
        retries,
        CheckoutFailure.compensating(
            CheckoutFailureReason.PAYMENT_TIMEOUT, CompensationStep.REFUND_PAYMENT),
        true);
  }

  protected static CheckoutProgress releasing(Instant deadline, int retries) {
    return new CheckoutProgress(
        CheckoutState.RELEASING_STOCK,
        Optional.of(deadline),
        retries,
        CheckoutFailure.compensating(
            CheckoutFailureReason.INVENTORY_TIMEOUT, CompensationStep.RELEASE_STOCK),
        false);
  }

  protected static CheckoutProgress stuck() {
    return new CheckoutProgress(
        CheckoutState.COMPENSATION_STUCK,
        Optional.empty(),
        3,
        CheckoutFailure.compensating(
            CheckoutFailureReason.PAYMENT_TIMEOUT, CompensationStep.REFUND_PAYMENT),
        true);
  }

  protected static CheckoutProgress completed() {
    return new CheckoutProgress(
        CheckoutState.COMPLETED, Optional.empty(), 0, CheckoutFailure.none(), true);
  }

  protected static CheckoutProgress failed(CheckoutFailureReason reason) {
    return new CheckoutProgress(
        CheckoutState.FAILED, Optional.empty(), 0, CheckoutFailure.failed(reason), true);
  }

  private static CheckoutSaga saga(UUID sagaId, UUID orderId, CheckoutProgress progress) {
    CheckoutData data =
        new CheckoutData(
            sagaId,
            orderId,
            List.of(new OrderLine(UUID.fromString("11111111-1111-1111-1111-111111111111"), 2)),
            TOTAL,
            EUR);
    return CheckoutSaga.restore(new CheckoutSnapshot(data, POLICY, progress));
  }
}
