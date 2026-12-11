package com.codeja.master_acdc.payments.domain.model;

/** Estado durable del pago de una saga de checkout. */
public enum PaymentStatus {
  PENDING,
  CAPTURING,
  CAPTURED,
  DECLINED,
  CAPTURE_UNCERTAIN,
  UNAVAILABLE,
  REFUNDING,
  REFUNDED
}
