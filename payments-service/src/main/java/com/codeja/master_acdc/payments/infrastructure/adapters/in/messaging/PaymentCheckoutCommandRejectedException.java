package com.codeja.master_acdc.payments.infrastructure.adapters.in.messaging;

/** Veneno del canal de comandos: sobre, clave o payload incompatibles con los contratos v1. */
final class PaymentCheckoutCommandRejectedException extends RuntimeException {
  PaymentCheckoutCommandRejectedException(String message) {
    super(message);
  }

  PaymentCheckoutCommandRejectedException(String message, Throwable cause) {
    super(message, cause);
  }
}
