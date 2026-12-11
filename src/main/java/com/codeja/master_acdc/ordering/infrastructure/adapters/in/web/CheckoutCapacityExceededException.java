package com.codeja.master_acdc.ordering.infrastructure.adapters.in.web;

/** La creación de pedido está llena: hay que reintentar cuando se libere el cupo. */
class CheckoutCapacityExceededException extends RuntimeException {
  CheckoutCapacityExceededException(Throwable cause) {
    super("Checkout capacity exceeded", cause);
  }
}
