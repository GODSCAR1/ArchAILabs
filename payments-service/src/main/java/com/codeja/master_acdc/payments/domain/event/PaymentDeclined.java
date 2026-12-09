package com.codeja.master_acdc.payments.domain.event;

import java.time.Instant;
import java.util.Objects;
import java.util.UUID;

/** No se cobró la compra; también cubre una captura posterior a su anulación. */
public record PaymentDeclined(UUID sagaId, Instant occurredAt) implements PaymentEvent {
  public PaymentDeclined {
    Objects.requireNonNull(sagaId, "sagaId is required");
    Objects.requireNonNull(occurredAt, "occurredAt is required");
  }
}
