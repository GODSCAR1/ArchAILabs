package com.codeja.master_acdc.payments.domain.exception;

/** El límite de concurrencia está lleno: seguro que la captura no llegó a la pasarela. */
public final class PaymentCapacityExceededException extends RuntimeException {
  public PaymentCapacityExceededException(String message) {
    super(message);
  }
}
