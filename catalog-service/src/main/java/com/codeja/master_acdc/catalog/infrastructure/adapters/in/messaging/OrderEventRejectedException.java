package com.codeja.master_acdc.catalog.infrastructure.adapters.in.messaging;

/** El evento no se puede proyectar y no debe reintentarse: va al topic de fallos. */
public class OrderEventRejectedException extends RuntimeException {

  public OrderEventRejectedException(String message) {
    super(message);
  }
}
