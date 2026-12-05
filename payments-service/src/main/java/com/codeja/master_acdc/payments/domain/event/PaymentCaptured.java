package com.codeja.master_acdc.payments.domain.event;

import java.time.Instant;
import java.util.Objects;
import java.util.UUID;

/** El importe de la compra quedó cobrado. */
public record PaymentCaptured(UUID sagaId, Instant occurredAt) implements PaymentEvent {
  public PaymentCaptured {
    Objects.requireNonNull(sagaId, "sagaId is required");
    Objects.requireNonNull(occurredAt, "occurredAt is required");
  }
}
