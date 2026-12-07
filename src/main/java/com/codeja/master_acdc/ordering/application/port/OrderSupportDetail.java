package com.codeja.master_acdc.ordering.application.port;

import com.codeja.master_acdc.ordering.domain.model.OrderStatus;
import java.time.Instant;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;
import org.jspecify.annotations.Nullable;

/** Resultado de aplicación de la consulta de soporte, leído solo de la vista proyectada. */
public record OrderSupportDetail(
    UUID id,
    OrderStatus status,
    boolean snapshotComplete,
    List<Entry> history,
    Optional<Saga> saga) {
  public OrderSupportDetail {
    Objects.requireNonNull(id, "Support detail id is required");
    Objects.requireNonNull(status, "Support detail status is required");
    history = List.copyOf(history);
    Objects.requireNonNull(saga, "Support saga presence must be explicit");
  }

  /** Entrada lógica de historia; {@code null} en identidad y tipo si es anterior a la vista. */
  public record Entry(
      @Nullable UUID eventId,
      @Nullable String type,
      Instant occurredAt,
      int aggregateVersion,
      int sagaVersion,
      int stepIndex,
      boolean progress,
      long sequence,
      Optional<Checkout> checkout,
      Optional<Rejection> rejection,
      @Nullable String legacyStatus) {
    public Entry {
      Objects.requireNonNull(occurredAt, "Support history time is required");
      Objects.requireNonNull(checkout, "Support checkout presence must be explicit");
      Objects.requireNonNull(rejection, "Support rejection presence must be explicit");
    }
  }

  public record Checkout(
      UUID sagaId,
      int sagaVersion,
      int stepIndex,
      String step,
      String state,
      int retries,
      Optional<String> reason,
      Optional<String> compensationStep,
      Optional<Instant> deadline) {
    public Checkout {
      Objects.requireNonNull(sagaId, "Checkout saga id is required");
      Objects.requireNonNull(step, "Checkout step is required");
      Objects.requireNonNull(state, "Checkout state is required");
      Objects.requireNonNull(reason, "Checkout reason presence must be explicit");
      Objects.requireNonNull(compensationStep, "Checkout compensation presence must be explicit");
      Objects.requireNonNull(deadline, "Checkout deadline presence must be explicit");
    }
  }

  public record Rejection(String reason) {
    public Rejection {
      Objects.requireNonNull(reason, "Rejection reason is required");
    }
  }

  public record Saga(
      UUID sagaId,
      int sagaVersion,
      String state,
      int retries,
      Optional<String> reason,
      Optional<String> compensationStep,
      Optional<Instant> deadline) {
    public Saga {
      Objects.requireNonNull(sagaId, "Saga id is required");
      Objects.requireNonNull(state, "Saga state is required");
      Objects.requireNonNull(reason, "Saga reason presence must be explicit");
      Objects.requireNonNull(compensationStep, "Saga compensation presence must be explicit");
      Objects.requireNonNull(deadline, "Saga deadline presence must be explicit");
    }
  }
}
