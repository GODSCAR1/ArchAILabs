package com.codeja.master_acdc.ordering.domain.exception;

/** Señala datos de checkout inválidos o un estado reconstruido incoherente. */
public class InvalidCheckoutException extends RuntimeException {

  public InvalidCheckoutException(String message) {
    super(message);
  }
}
