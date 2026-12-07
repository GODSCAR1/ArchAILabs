package com.codeja.master_acdc.ordering.application.port;

import java.time.Instant;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;

/** Hecho de lectura validado; conserva versiones independientes de pedido y coordinador. */
public record OrderSupportProjectionEvent(
    Header header, Optional<Progress> checkout, Optional<Rejection> rejection) {
  public OrderSupportProjectionEvent {
    Objects.requireNonNull(header, "Validated support event header is required");
    Objects.requireNonNull(checkout, "Checkout presence must be explicit");
    Objects.requireNonNull(rejection, "Rejection presence must be explicit");
  }

  public record Header(
      UUID eventId, String type, UUID orderId, int aggregateVersion, Instant occurredAt) {
    public Header {
      Objects.requireNonNull(eventId, "Validated integration event id is required");
      Objects.requireNonNull(type, "Validated integration type is required");
      Objects.requireNonNull(orderId, "Validated order id is required");
      Objects.requireNonNull(occurredAt, "Validated event time is required");
      if (aggregateVersion < 1) {
        throw new IllegalArgumentException("invalid-event-version");
      }
    }
  }

  public record Progress(
      UUID sagaId, int sagaVersion, int stepIndex, String step, Snapshot snapshot) {
    public Progress {
      Objects.requireNonNull(sagaId, "Validated saga id is required");
      Objects.requireNonNull(step, "Validated checkout step is required");
      Objects.requireNonNull(snapshot, "Validated checkout snapshot is required");
      if (sagaVersion < 1 || stepIndex < 0 || stepIndex > 1) {
        throw new IllegalArgumentException("invalid-checkout-position");
      }
    }
  }

  public record Snapshot(
      String state,
      int retries,
      Optional<String> reason,
      Optional<String> compensationStep,
      Optional<Instant> deadline) {
    public Snapshot {
      Objects.requireNonNull(state, "Validated checkout state is required");
      Objects.requireNonNull(reason, "Reason presence must be explicit");
      Objects.requireNonNull(compensationStep, "Compensation presence must be explicit");
      Objects.requireNonNull(deadline, "Deadline presence must be explicit");
      if (retries < 0 || retries > 3) {
        throw new IllegalArgumentException("invalid-checkout-retries");
      }
    }
  }

  public record Rejection(UUID sagaId, String reason) {
    public Rejection {
      Objects.requireNonNull(sagaId, "Validated rejection saga id is required");
      Objects.requireNonNull(reason, "Validated rejection reason is required");
    }
  }
}
