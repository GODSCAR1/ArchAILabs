package com.codeja.master_acdc.payments.domain.event;

import com.codeja.master_acdc.payments.domain.model.PaymentUnavailableReason;
import java.time.Instant;
import java.util.Objects;
import java.util.UUID;

/** No se llamó a la pasarela: seguro que no se cobró. */
public record PaymentUnavailable(UUID sagaId, PaymentUnavailableReason reason, Instant occurredAt)
    implements PaymentEvent {
  public PaymentUnavailable {
    Objects.requireNonNull(sagaId, "sagaId is required");
    Objects.requireNonNull(reason, "reason is required");
    Objects.requireNonNull(occurredAt, "occurredAt is required");
  }
}
