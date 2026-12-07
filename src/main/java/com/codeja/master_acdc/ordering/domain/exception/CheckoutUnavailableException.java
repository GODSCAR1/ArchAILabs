package com.codeja.master_acdc.ordering.domain.exception;

/** El almacenamiento del progreso o de sus comandos no está disponible. */
public final class CheckoutUnavailableException extends RuntimeException {
  public CheckoutUnavailableException(String message, Throwable cause) {
    super(message, cause);
  }
}
