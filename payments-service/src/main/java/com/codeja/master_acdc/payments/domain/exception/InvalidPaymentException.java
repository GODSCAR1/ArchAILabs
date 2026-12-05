package com.codeja.master_acdc.payments.domain.exception;

/** Importe, moneda o estado incompatibles con las invariantes del pago. */
public final class InvalidPaymentException extends RuntimeException {
  public InvalidPaymentException(String message) {
    super(message);
  }
}
