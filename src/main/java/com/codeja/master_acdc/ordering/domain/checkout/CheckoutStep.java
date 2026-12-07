package com.codeja.master_acdc.ordering.domain.checkout;

/** Pasos aceptados de la compra y de su recuperación, no confirmaciones de envío. */
public enum CheckoutStep {
  CHECKOUT_STARTED,
  STOCK_RESERVED,
  STOCK_REJECTED,
  PAYMENT_CAPTURED,
  PAYMENT_DECLINED,
  INVENTORY_TIMEOUT,
  PAYMENT_TIMEOUT,
  REFUND_STARTED,
  RELEASE_STARTED,
  PAYMENT_REFUNDED,
  STOCK_RELEASED,
  COMPENSATION_RETRIED,
  COMPENSATION_STUCK,
  COMPENSATION_RELAUNCHED
}
