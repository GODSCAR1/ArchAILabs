package com.codeja.master_acdc.payments.infrastructure.adapters.in.messaging;

/** Tipo de comando admitido en {@code payments.checkout-commands}. */
enum PaymentCheckoutType {
  CAPTURE_PAYMENT,
  REFUND_PAYMENT
}
