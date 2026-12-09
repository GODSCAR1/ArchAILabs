package com.codeja.master_acdc.payments.domain.exception;

import java.util.UUID;

/** Un comando reutiliza la saga con otro pedido, importe o moneda ya fijados. */
public final class PaymentConflictException extends RuntimeException {
  public PaymentConflictException(UUID sagaId, String message) {
    super("Payment " + sagaId + " conflicts with the command: " + message);
  }
}
