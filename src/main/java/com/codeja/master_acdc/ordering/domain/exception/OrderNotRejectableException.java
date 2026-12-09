package com.codeja.master_acdc.ordering.domain.exception;

import java.util.UUID;

/** Señala que un pedido solo puede rechazarse desde PENDING. */
public class OrderNotRejectableException extends RuntimeException {

  public OrderNotRejectableException(UUID id) {
    super("order not rejectable: " + id);
  }
}
