package com.codeja.master_acdc.payments.domain.model;

/** Motivo por el que la captura no llegó a la pasarela: seguro que no se cobró. */
public enum PaymentUnavailableReason {
  PAYMENT_GATEWAY_UNAVAILABLE,
  PAYMENT_CAPACITY_EXCEEDED
}
