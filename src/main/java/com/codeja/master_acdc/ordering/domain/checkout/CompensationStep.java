package com.codeja.master_acdc.ordering.domain.checkout;

/** Compensaciones idempotentes de la SAGA, en orden inverso. */
public enum CompensationStep {
  REFUND_PAYMENT,
  RELEASE_STOCK
}
