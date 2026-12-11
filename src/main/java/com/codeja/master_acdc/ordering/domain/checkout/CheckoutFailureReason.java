package com.codeja.master_acdc.ordering.domain.checkout;

/** Motivos cerrados de fallo de una compra. */
public enum CheckoutFailureReason {
  INSUFFICIENT_STOCK,
  UNKNOWN_PRODUCT,
  PAYMENT_DECLINED,
  INVENTORY_TIMEOUT,
  PAYMENT_TIMEOUT,
  PAYMENT_GATEWAY_UNAVAILABLE,
  PAYMENT_CAPACITY_EXCEEDED
}
