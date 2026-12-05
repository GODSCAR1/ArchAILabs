package com.codeja.master_acdc.ordering.domain.checkout;

import java.util.Optional;

/** Fallo conservado durante la compra: motivo y, si aplica, compensación en curso. */
public record CheckoutFailure(
    Optional<CheckoutFailureReason> reason, Optional<CompensationStep> step) {

  public static CheckoutFailure none() {
    return new CheckoutFailure(Optional.empty(), Optional.empty());
  }

  public static CheckoutFailure failed(CheckoutFailureReason reason) {
    return new CheckoutFailure(Optional.of(reason), Optional.empty());
  }

  public static CheckoutFailure compensating(CheckoutFailureReason reason, CompensationStep step) {
    return new CheckoutFailure(Optional.of(reason), Optional.of(step));
  }
}
