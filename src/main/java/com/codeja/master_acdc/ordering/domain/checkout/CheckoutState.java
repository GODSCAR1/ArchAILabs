package com.codeja.master_acdc.ordering.domain.checkout;

/** Estados del coordinador del checkout. */
public enum CheckoutState {
  RESERVING_STOCK,
  CAPTURING_PAYMENT,
  ISSUING_INVOICE,
  COMPLETED,
  REFUNDING_PAYMENT,
  RELEASING_STOCK,
  COMPENSATION_STUCK,
  FAILED
}
