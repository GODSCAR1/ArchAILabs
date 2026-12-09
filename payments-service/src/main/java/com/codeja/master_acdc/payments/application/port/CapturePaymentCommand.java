package com.codeja.master_acdc.payments.application.port;

import java.math.BigDecimal;
import java.util.Objects;
import java.util.UUID;

/** Comando CapturePayment: cobra el importe fijado al iniciar la compra. */
public record CapturePaymentCommand(UUID sagaId, UUID orderId, BigDecimal total, String currency) {
  public CapturePaymentCommand {
    Objects.requireNonNull(sagaId, "sagaId is required");
    Objects.requireNonNull(orderId, "orderId is required");
    Objects.requireNonNull(total, "total is required");
    Objects.requireNonNull(currency, "currency is required");
  }
}
