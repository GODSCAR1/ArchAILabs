package com.codeja.master_acdc.payments.domain.exception;

/** El circuito está abierto: seguro que la captura no llegó a la pasarela. */
public final class PaymentGatewayUnavailableException extends RuntimeException {
  public PaymentGatewayUnavailableException(String message) {
    super(message);
  }
}
