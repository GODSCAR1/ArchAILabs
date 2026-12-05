package com.codeja.master_acdc.payments.domain.port;

import com.codeja.master_acdc.payments.domain.model.CaptureOutcome;
import java.math.BigDecimal;
import java.util.UUID;

/** Puerto de salida de la pasarela simulada; sus operaciones son idempotentes por saga. */
public interface PaymentGateway {
  CaptureOutcome capture(UUID sagaId, BigDecimal total, String currency);

  void refund(UUID sagaId, BigDecimal total, String currency);
}
