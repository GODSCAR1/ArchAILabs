package com.codeja.master_acdc.ordering.domain.checkout;

import java.math.BigDecimal;
import java.time.Duration;
import java.time.Instant;
import java.util.Currency;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.jspecify.annotations.Nullable;

final class CheckoutSagaFixture {
  static final Instant NOW = Instant.parse("2026-12-01T10:00:00Z");
  static final Duration RESERVATION_TIMEOUT = Duration.ofSeconds(10);
  static final Duration PAYMENT_TIMEOUT = Duration.ofSeconds(30);
  static final Duration REFUND_TIMEOUT = Duration.ofSeconds(30);
  static final Duration RELEASE_TIMEOUT = Duration.ofSeconds(10);
  static final Duration INVOICE_TIMEOUT = Duration.ofSeconds(30);
  static final UUID SAGA_ID = UUID.fromString("11111111-1111-1111-1111-111111111111");
  static final UUID OTHER_SAGA_ID = UUID.fromString("22222222-2222-2222-2222-222222222222");
  static final UUID ORDER_ID = UUID.fromString("33333333-3333-3333-3333-333333333333");
  static final UUID PRODUCT_A = UUID.fromString("44444444-4444-4444-4444-444444444444");
  static final UUID PRODUCT_B = UUID.fromString("55555555-5555-5555-5555-555555555555");
  static final BigDecimal TOTAL = new BigDecimal("25.30");
  static final Currency EUR = Currency.getInstance("EUR");
  static final CheckoutPolicy POLICY =
      new CheckoutPolicy(
          RESERVATION_TIMEOUT, PAYMENT_TIMEOUT, REFUND_TIMEOUT, RELEASE_TIMEOUT, INVOICE_TIMEOUT);
  static final List<com.codeja.master_acdc.ordering.domain.model.OrderLine> LINES =
      List.of(
          new com.codeja.master_acdc.ordering.domain.model.OrderLine(PRODUCT_A, 2),
          new com.codeja.master_acdc.ordering.domain.model.OrderLine(PRODUCT_B, 1));
  static final CheckoutData DATA = new CheckoutData(SAGA_ID, ORDER_ID, LINES, TOTAL, EUR);

  enum Entry {
    STOCK_RESERVED(
        (saga, at) -> saga.on(new CheckoutReply.StockReserved(SAGA_ID), at),
        (saga, at) -> saga.on(new CheckoutReply.StockReserved(OTHER_SAGA_ID), at)),
    STOCK_REJECTED(
        (saga, at) ->
            saga.on(
                new CheckoutReply.StockRejected(SAGA_ID, CheckoutFailureReason.INSUFFICIENT_STOCK),
                at),
        (saga, at) ->
            saga.on(
                new CheckoutReply.StockRejected(
                    OTHER_SAGA_ID, CheckoutFailureReason.INSUFFICIENT_STOCK),
                at)),
    PAYMENT_CAPTURED(
        (saga, at) -> saga.on(new CheckoutReply.PaymentCaptured(SAGA_ID), at),
        (saga, at) -> saga.on(new CheckoutReply.PaymentCaptured(OTHER_SAGA_ID), at)),
    PAYMENT_DECLINED(
        (saga, at) -> saga.on(new CheckoutReply.PaymentDeclined(SAGA_ID), at),
        (saga, at) -> saga.on(new CheckoutReply.PaymentDeclined(OTHER_SAGA_ID), at)),
    PAYMENT_REFUNDED(
        (saga, at) -> saga.on(new CheckoutReply.PaymentRefunded(SAGA_ID), at),
        (saga, at) -> saga.on(new CheckoutReply.PaymentRefunded(OTHER_SAGA_ID), at)),
    STOCK_RELEASED(
        (saga, at) -> saga.on(new CheckoutReply.StockReleased(SAGA_ID), at),
        (saga, at) -> saga.on(new CheckoutReply.StockReleased(OTHER_SAGA_ID), at)),
    TIMEOUT(
        (saga, at) -> saga.on(new CheckoutTimeout(SAGA_ID), at),
        (saga, at) -> saga.on(new CheckoutTimeout(OTHER_SAGA_ID), at)),
    RETRY(
        (saga, at) -> saga.on(new RetryCompensation(SAGA_ID), at),
        (saga, at) -> saga.on(new RetryCompensation(OTHER_SAGA_ID), at));

    private final EntryAction normal;
    private final EntryAction wrongSaga;

    Entry(EntryAction normal, EntryAction wrongSaga) {
      this.normal = normal;
      this.wrongSaga = wrongSaga;
    }

    void apply(CheckoutSaga saga, Instant at) {
      normal.run(saga, at);
    }

    void applyWrongSaga(CheckoutSaga saga, Instant at) {
      wrongSaga.run(saga, at);
    }
  }

  @FunctionalInterface
  interface EntryAction {
    void run(CheckoutSaga saga, Instant at);
  }

  private CheckoutSagaFixture() {}

  static CheckoutSaga placed() {
    return CheckoutSaga.place(DATA, POLICY, NOW);
  }

  static CheckoutSaga inState(CheckoutState state) {
    return CheckoutSaga.restore(snapshotFor(state));
  }

  static CheckoutSaga issuing(int retries) {
    return CheckoutSaga.restore(
        snapshot(
            progress(
                CheckoutState.ISSUING_INVOICE,
                NOW.plus(INVOICE_TIMEOUT),
                retries,
                CheckoutFailure.none(),
                true)));
  }

  static CheckoutSaga refunding(int retries) {
    return CheckoutSaga.restore(
        snapshot(
            progress(
                CheckoutState.REFUNDING_PAYMENT,
                NOW.plus(REFUND_TIMEOUT),
                retries,
                CheckoutFailure.compensating(
                    CheckoutFailureReason.PAYMENT_TIMEOUT, CompensationStep.REFUND_PAYMENT),
                true)));
  }

  static CheckoutSaga releasing(
      CheckoutFailureReason reason, boolean paymentRequested, int retries) {
    return CheckoutSaga.restore(
        snapshot(
            progress(
                CheckoutState.RELEASING_STOCK,
                NOW.plus(RELEASE_TIMEOUT),
                retries,
                CheckoutFailure.compensating(reason, CompensationStep.RELEASE_STOCK),
                paymentRequested)));
  }

  static CheckoutSaga stuck(CompensationStep step, boolean paymentRequested) {
    CheckoutFailureReason reason =
        step == CompensationStep.REFUND_PAYMENT
            ? CheckoutFailureReason.PAYMENT_TIMEOUT
            : CheckoutFailureReason.INVENTORY_TIMEOUT;
    return CheckoutSaga.restore(
        snapshot(
            progress(
                CheckoutState.COMPENSATION_STUCK,
                null,
                3,
                CheckoutFailure.compensating(reason, step),
                paymentRequested)));
  }

  static CheckoutSaga failed(CheckoutFailureReason reason, boolean paymentRequested) {
    return CheckoutSaga.restore(
        snapshot(
            progress(
                CheckoutState.FAILED, null, 0, CheckoutFailure.failed(reason), paymentRequested)));
  }

  static CheckoutSnapshot snapshotFor(CheckoutState state) {
    return snapshot(progressFor(state));
  }

  private static CheckoutProgress progressFor(CheckoutState state) {
    return switch (state) {
      case RESERVING_STOCK -> reservingProgress();
      case CAPTURING_PAYMENT -> capturingProgress();
      case ISSUING_INVOICE -> issuingProgress();
      case COMPLETED -> completedProgress();
      case REFUNDING_PAYMENT -> refundingProgress();
      case RELEASING_STOCK -> releasingProgress();
      case COMPENSATION_STUCK -> stuckProgress();
      case FAILED -> failedProgress();
    };
  }

  private static CheckoutProgress reservingProgress() {
    return progress(
        CheckoutState.RESERVING_STOCK,
        NOW.plus(RESERVATION_TIMEOUT),
        0,
        CheckoutFailure.none(),
        false);
  }

  private static CheckoutProgress capturingProgress() {
    return progress(
        CheckoutState.CAPTURING_PAYMENT,
        NOW.plus(PAYMENT_TIMEOUT),
        0,
        CheckoutFailure.none(),
        true);
  }

  private static CheckoutProgress issuingProgress() {
    return progress(
        CheckoutState.ISSUING_INVOICE, NOW.plus(INVOICE_TIMEOUT), 0, CheckoutFailure.none(), true);
  }

  private static CheckoutProgress completedProgress() {
    return progress(CheckoutState.COMPLETED, null, 0, CheckoutFailure.none(), true);
  }

  private static CheckoutProgress refundingProgress() {
    return progress(
        CheckoutState.REFUNDING_PAYMENT,
        NOW.plus(REFUND_TIMEOUT),
        0,
        CheckoutFailure.compensating(
            CheckoutFailureReason.PAYMENT_TIMEOUT, CompensationStep.REFUND_PAYMENT),
        true);
  }

  private static CheckoutProgress releasingProgress() {
    return progress(
        CheckoutState.RELEASING_STOCK,
        NOW.plus(RELEASE_TIMEOUT),
        0,
        CheckoutFailure.compensating(
            CheckoutFailureReason.INVENTORY_TIMEOUT, CompensationStep.RELEASE_STOCK),
        false);
  }

  private static CheckoutProgress stuckProgress() {
    return progress(
        CheckoutState.COMPENSATION_STUCK,
        null,
        3,
        CheckoutFailure.compensating(
            CheckoutFailureReason.INVENTORY_TIMEOUT, CompensationStep.RELEASE_STOCK),
        false);
  }

  private static CheckoutProgress failedProgress() {
    return progress(
        CheckoutState.FAILED,
        null,
        0,
        CheckoutFailure.failed(CheckoutFailureReason.INSUFFICIENT_STOCK),
        false);
  }

  static CheckoutSnapshot snapshot(CheckoutProgress progress) {
    return new CheckoutSnapshot(DATA, POLICY, progress);
  }

  static CheckoutProgress progress(
      CheckoutState state,
      @Nullable Instant deadline,
      int retries,
      CheckoutFailure failure,
      boolean paymentRequested) {
    return new CheckoutProgress(
        state, Optional.ofNullable(deadline), retries, failure, paymentRequested);
  }
}
