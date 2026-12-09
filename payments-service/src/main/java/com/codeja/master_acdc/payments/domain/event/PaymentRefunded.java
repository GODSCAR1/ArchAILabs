package com.codeja.master_acdc.payments.domain.event;

import java.time.Instant;
import java.util.Objects;
import java.util.UUID;

/** El cobro de la compra quedó anulado o no había ninguno que anular. */
public record PaymentRefunded(UUID sagaId, Instant occurredAt) implements PaymentEvent {
  public PaymentRefunded {
    Objects.requireNonNull(sagaId, "sagaId is required");
    Objects.requireNonNull(occurredAt, "occurredAt is required");
  }
}
