package com.codeja.master_acdc.payments.domain.event;

import java.time.Instant;
import java.util.UUID;

/** Respuesta de negocio que el pago encola en su outbox. */
public sealed interface PaymentEvent
    permits PaymentCaptured, PaymentDeclined, PaymentRefunded, PaymentUnavailable {
  UUID sagaId();

  Instant occurredAt();
}
