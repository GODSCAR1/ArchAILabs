package com.codeja.master_acdc.ordering.domain.checkout;

import com.codeja.master_acdc.ordering.domain.exception.InvalidCheckoutException;
import java.util.Optional;

/** Invariantes de un snapshot reconstruido: cada estado exige sus datos de decisión. */
final class CheckoutCoherence {

  private CheckoutCoherence() {}

  static void validate(CheckoutProgress progress) {
    if (progress.retries() < 0) {
      throw new InvalidCheckoutException("checkout retries out of range");
    }
    if (!stateIsCoherent(progress)) {
      throw new InvalidCheckoutException("checkout snapshot is incoherent");
    }
  }

  private static boolean stateIsCoherent(CheckoutProgress progress) {
    return switch (progress.state()) {
      case RESERVING_STOCK -> reservingIsCoherent(progress);
      case CAPTURING_PAYMENT -> capturingIsCoherent(progress);
      case ISSUING_INVOICE -> issuingInvoiceIsCoherent(progress);
      case REFUNDING_PAYMENT -> refundingIsCoherent(progress);
      case RELEASING_STOCK -> releasingIsCoherent(progress);
      case COMPENSATION_STUCK -> stuckIsCoherent(progress);
      case COMPLETED -> completedIsCoherent(progress);
      case FAILED -> failedIsCoherent(progress);
    };
  }

  private static boolean reservingIsCoherent(CheckoutProgress progress) {
    return !progress.paymentRequested()
        && progress.deadline().isPresent()
        && progress.failure().reason().isEmpty()
        && progress.failure().step().isEmpty()
        && progress.retries() == 0;
  }

  private static boolean capturingIsCoherent(CheckoutProgress progress) {
    return progress.paymentRequested()
        && progress.deadline().isPresent()
        && progress.failure().reason().isEmpty()
        && progress.failure().step().isEmpty()
        && progress.retries() == 0;
  }

  private static boolean issuingInvoiceIsCoherent(CheckoutProgress progress) {
    return progress.paymentRequested()
        && progress.deadline().isPresent()
        && progress.failure().reason().isEmpty()
        && progress.failure().step().isEmpty();
  }

  private static boolean refundingIsCoherent(CheckoutProgress progress) {
    return progress.paymentRequested()
        && progress.deadline().isPresent()
        && progress.retries() <= CheckoutSaga.MAX_RETRIES
        && progress.failure().reason().equals(Optional.of(CheckoutFailureReason.PAYMENT_TIMEOUT))
        && progress.failure().step().equals(Optional.of(CompensationStep.REFUND_PAYMENT));
  }

  private static boolean releasingIsCoherent(CheckoutProgress progress) {
    return progress.deadline().isPresent()
        && progress.retries() <= CheckoutSaga.MAX_RETRIES
        && progress.failure().reason().isPresent()
        && progress.failure().step().equals(Optional.of(CompensationStep.RELEASE_STOCK));
  }

  private static boolean stuckIsCoherent(CheckoutProgress progress) {
    return progress.deadline().isEmpty()
        && progress.failure().reason().isPresent()
        && progress.failure().step().isPresent()
        && progress.retries() == CheckoutSaga.MAX_RETRIES
        && (!progress.failure().step().equals(Optional.of(CompensationStep.REFUND_PAYMENT))
            || progress.paymentRequested());
  }

  private static boolean completedIsCoherent(CheckoutProgress progress) {
    return progress.paymentRequested()
        && progress.deadline().isEmpty()
        && progress.failure().reason().isEmpty()
        && progress.failure().step().isEmpty();
  }

  private static boolean failedIsCoherent(CheckoutProgress progress) {
    return progress.deadline().isEmpty()
        && progress.failure().reason().isPresent()
        && progress.failure().step().isEmpty()
        && progress.retries() == 0;
  }
}
