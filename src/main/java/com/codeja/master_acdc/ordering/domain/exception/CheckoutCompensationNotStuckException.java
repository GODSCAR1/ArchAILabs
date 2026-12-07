package com.codeja.master_acdc.ordering.domain.exception;

/** La compra no está en el paso atascado que el relanzamiento administrativo requiere. */
public final class CheckoutCompensationNotStuckException extends RuntimeException {
  public CheckoutCompensationNotStuckException(String message) {
    super(message);
  }
}
