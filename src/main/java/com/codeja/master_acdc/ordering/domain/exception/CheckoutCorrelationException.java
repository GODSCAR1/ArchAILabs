package com.codeja.master_acdc.ordering.domain.exception;

import java.util.UUID;

/** Señala un mensaje dirigido a otra SAGA. */
public class CheckoutCorrelationException extends RuntimeException {

  public CheckoutCorrelationException(UUID expected, UUID actual) {
    super("checkout saga id mismatch: expected " + expected + " but was " + actual);
  }
}
