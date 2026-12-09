package com.codeja.master_acdc.ordering.domain.checkout;

import static com.codeja.master_acdc.ordering.domain.checkout.CheckoutSagaFixture.INVOICE_TIMEOUT;
import static com.codeja.master_acdc.ordering.domain.checkout.CheckoutSagaFixture.NOW;
import static com.codeja.master_acdc.ordering.domain.checkout.CheckoutSagaFixture.PAYMENT_TIMEOUT;
import static com.codeja.master_acdc.ordering.domain.checkout.CheckoutSagaFixture.REFUND_TIMEOUT;
import static com.codeja.master_acdc.ordering.domain.checkout.CheckoutSagaFixture.RELEASE_TIMEOUT;
import static com.codeja.master_acdc.ordering.domain.checkout.CheckoutSagaFixture.RESERVATION_TIMEOUT;
import static com.codeja.master_acdc.ordering.domain.checkout.CheckoutSagaFixture.progress;

import java.util.Optional;
import java.util.stream.Stream;

/** Snapshots incoherentes por estado, para probar que la reconstrucción los rechaza. */
final class CheckoutSagaIncoherentProgresses {

  private CheckoutSagaIncoherentProgresses() {}

  static Stream<CheckoutProgress> all() {
    return Stream.of(
            reserving(),
            capturing(),
            issuing(),
            refunding(),
            releasing(),
            stuck(),
            completed(),
            failed())
        .flatMap(stream -> stream);
  }

  private static Stream<CheckoutProgress> reserving() {
    return Stream.of(
        progress(CheckoutState.RESERVING_STOCK, NOW.plus(RESERVATION_TIMEOUT), -1, none(), false),
        progress(CheckoutState.RESERVING_STOCK, NOW.plus(RESERVATION_TIMEOUT), 4, none(), false),
        progress(CheckoutState.RESERVING_STOCK, null, 0, none(), false),
        progress(CheckoutState.RESERVING_STOCK, NOW.plus(RESERVATION_TIMEOUT), 0, none(), true),
        progress(CheckoutState.RESERVING_STOCK, NOW.plus(RESERVATION_TIMEOUT), 1, none(), false),
        progress(
            CheckoutState.RESERVING_STOCK,
            NOW.plus(RESERVATION_TIMEOUT),
            0,
            stepOnly(CompensationStep.RELEASE_STOCK),
            false),
        progress(
            CheckoutState.RESERVING_STOCK,
            NOW.plus(RESERVATION_TIMEOUT),
            0,
            CheckoutFailure.failed(CheckoutFailureReason.INSUFFICIENT_STOCK),
            false));
  }

  private static Stream<CheckoutProgress> capturing() {
    return Stream.of(
        progress(CheckoutState.CAPTURING_PAYMENT, NOW.plus(PAYMENT_TIMEOUT), 0, none(), false),
        progress(CheckoutState.CAPTURING_PAYMENT, null, 0, none(), true),
        progress(CheckoutState.CAPTURING_PAYMENT, NOW.plus(PAYMENT_TIMEOUT), 1, none(), true),
        progress(
            CheckoutState.CAPTURING_PAYMENT,
            NOW.plus(PAYMENT_TIMEOUT),
            0,
            stepOnly(CompensationStep.REFUND_PAYMENT),
            true),
        progress(
            CheckoutState.CAPTURING_PAYMENT,
            NOW.plus(PAYMENT_TIMEOUT),
            0,
            CheckoutFailure.failed(CheckoutFailureReason.PAYMENT_DECLINED),
            true));
  }

  private static Stream<CheckoutProgress> issuing() {
    return Stream.of(
        progress(CheckoutState.ISSUING_INVOICE, NOW.plus(INVOICE_TIMEOUT), 0, none(), false),
        progress(CheckoutState.ISSUING_INVOICE, null, 0, none(), true),
        progress(
            CheckoutState.ISSUING_INVOICE,
            NOW.plus(INVOICE_TIMEOUT),
            0,
            stepOnly(CompensationStep.REFUND_PAYMENT),
            true),
        progress(
            CheckoutState.ISSUING_INVOICE,
            NOW.plus(INVOICE_TIMEOUT),
            0,
            CheckoutFailure.failed(CheckoutFailureReason.PAYMENT_TIMEOUT),
            true));
  }

  private static Stream<CheckoutProgress> refunding() {
    return Stream.of(
        progress(
            CheckoutState.REFUNDING_PAYMENT,
            NOW.plus(REFUND_TIMEOUT),
            0,
            CheckoutFailure.compensating(
                CheckoutFailureReason.PAYMENT_TIMEOUT, CompensationStep.REFUND_PAYMENT),
            false),
        progress(
            CheckoutState.REFUNDING_PAYMENT,
            null,
            0,
            CheckoutFailure.compensating(
                CheckoutFailureReason.PAYMENT_TIMEOUT, CompensationStep.REFUND_PAYMENT),
            true),
        progress(
            CheckoutState.REFUNDING_PAYMENT,
            NOW.plus(REFUND_TIMEOUT),
            0,
            CheckoutFailure.compensating(
                CheckoutFailureReason.PAYMENT_DECLINED, CompensationStep.REFUND_PAYMENT),
            true),
        progress(
            CheckoutState.REFUNDING_PAYMENT,
            NOW.plus(REFUND_TIMEOUT),
            0,
            CheckoutFailure.compensating(
                CheckoutFailureReason.PAYMENT_TIMEOUT, CompensationStep.RELEASE_STOCK),
            true),
        progress(
            CheckoutState.REFUNDING_PAYMENT,
            NOW.plus(REFUND_TIMEOUT),
            4,
            CheckoutFailure.compensating(
                CheckoutFailureReason.PAYMENT_TIMEOUT, CompensationStep.REFUND_PAYMENT),
            true));
  }

  private static Stream<CheckoutProgress> releasing() {
    return Stream.of(
        progress(CheckoutState.RELEASING_STOCK, NOW.plus(RELEASE_TIMEOUT), 0, none(), false),
        progress(
            CheckoutState.RELEASING_STOCK,
            NOW.plus(RELEASE_TIMEOUT),
            -1,
            CheckoutFailure.compensating(
                CheckoutFailureReason.INVENTORY_TIMEOUT, CompensationStep.RELEASE_STOCK),
            false),
        progress(
            CheckoutState.RELEASING_STOCK,
            NOW.plus(RELEASE_TIMEOUT),
            4,
            CheckoutFailure.compensating(
                CheckoutFailureReason.INVENTORY_TIMEOUT, CompensationStep.RELEASE_STOCK),
            false),
        progress(
            CheckoutState.RELEASING_STOCK,
            NOW.plus(RELEASE_TIMEOUT),
            0,
            stepOnly(CompensationStep.RELEASE_STOCK),
            false),
        progress(
            CheckoutState.RELEASING_STOCK,
            null,
            0,
            CheckoutFailure.compensating(
                CheckoutFailureReason.INVENTORY_TIMEOUT, CompensationStep.RELEASE_STOCK),
            false),
        progress(
            CheckoutState.RELEASING_STOCK,
            NOW.plus(RELEASE_TIMEOUT),
            0,
            CheckoutFailure.compensating(
                CheckoutFailureReason.INVENTORY_TIMEOUT, CompensationStep.REFUND_PAYMENT),
            false));
  }

  private static Stream<CheckoutProgress> stuck() {
    return Stream.of(
        progress(CheckoutState.COMPENSATION_STUCK, null, 3, none(), false),
        progress(
            CheckoutState.COMPENSATION_STUCK,
            null,
            3,
            stepOnly(CompensationStep.RELEASE_STOCK),
            false),
        progress(
            CheckoutState.COMPENSATION_STUCK,
            null,
            3,
            CheckoutFailure.failed(CheckoutFailureReason.INVENTORY_TIMEOUT),
            false),
        progress(
            CheckoutState.COMPENSATION_STUCK,
            NOW.plus(RELEASE_TIMEOUT),
            3,
            CheckoutFailure.compensating(
                CheckoutFailureReason.INVENTORY_TIMEOUT, CompensationStep.RELEASE_STOCK),
            false),
        progress(
            CheckoutState.COMPENSATION_STUCK,
            null,
            2,
            CheckoutFailure.compensating(
                CheckoutFailureReason.PAYMENT_TIMEOUT, CompensationStep.REFUND_PAYMENT),
            true),
        progress(
            CheckoutState.COMPENSATION_STUCK,
            null,
            3,
            CheckoutFailure.compensating(
                CheckoutFailureReason.PAYMENT_TIMEOUT, CompensationStep.REFUND_PAYMENT),
            false));
  }

  private static Stream<CheckoutProgress> completed() {
    return Stream.of(
        progress(CheckoutState.COMPLETED, null, 0, none(), false),
        progress(CheckoutState.COMPLETED, NOW.plus(RELEASE_TIMEOUT), 0, none(), true),
        progress(CheckoutState.COMPLETED, null, 0, stepOnly(CompensationStep.RELEASE_STOCK), true),
        progress(
            CheckoutState.COMPLETED,
            null,
            0,
            CheckoutFailure.failed(CheckoutFailureReason.INSUFFICIENT_STOCK),
            true));
  }

  private static Stream<CheckoutProgress> failed() {
    return Stream.of(
        progress(CheckoutState.FAILED, null, 0, none(), true),
        progress(
            CheckoutState.FAILED,
            NOW.plus(RELEASE_TIMEOUT),
            0,
            CheckoutFailure.failed(CheckoutFailureReason.PAYMENT_DECLINED),
            true),
        progress(
            CheckoutState.FAILED,
            null,
            0,
            CheckoutFailure.compensating(
                CheckoutFailureReason.INVENTORY_TIMEOUT, CompensationStep.RELEASE_STOCK),
            false),
        progress(
            CheckoutState.FAILED,
            null,
            1,
            CheckoutFailure.failed(CheckoutFailureReason.INSUFFICIENT_STOCK),
            false));
  }

  private static CheckoutFailure none() {
    return CheckoutFailure.none();
  }

  private static CheckoutFailure stepOnly(CompensationStep step) {
    return new CheckoutFailure(Optional.empty(), Optional.of(step));
  }
}
