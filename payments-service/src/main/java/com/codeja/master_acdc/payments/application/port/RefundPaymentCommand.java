package com.codeja.master_acdc.payments.application.port;

import java.util.Objects;
import java.util.UUID;

/** Comando RefundPayment: anula el cobro de la compra. */
public record RefundPaymentCommand(UUID sagaId, UUID orderId) {
  public RefundPaymentCommand {
    Objects.requireNonNull(sagaId, "sagaId is required");
    Objects.requireNonNull(orderId, "orderId is required");
  }
}
