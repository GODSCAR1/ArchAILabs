package com.codeja.master_acdc.ordering.domain.exception;

/** Otra operación confirmó una versión distinta de la compra antes que este relanzamiento. */
public final class CheckoutConflictException extends RuntimeException {
  public CheckoutConflictException(String message, Throwable cause) {
    super(message, cause);
  }
}
