package com.codeja.master_acdc.payments.domain.exception;

/** Fallo de la pasarela al devolver: infraestructura, se reintenta sin agotamiento ni DLT. */
public final class PaymentGatewayInfrastructureException extends RuntimeException {
  public PaymentGatewayInfrastructureException(String message, Throwable cause) {
    super(message, cause);
  }
}
