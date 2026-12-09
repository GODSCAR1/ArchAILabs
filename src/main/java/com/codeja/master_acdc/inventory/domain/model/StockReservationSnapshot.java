package com.codeja.master_acdc.inventory.domain.model;

import java.util.List;
import java.util.UUID;
import org.jspecify.annotations.Nullable;

/** Estado completo de una reserva de checkout para reconstruirla desde persistencia. */
public record StockReservationSnapshot(
    UUID sagaId,
    UUID orderId,
    ReservationState state,
    @Nullable List<StockLine> lines,
    @Nullable StockReservationOutcome reserveResult,
    boolean cancelledBeforeCreation) {

  public StockReservationSnapshot {
    lines = lines == null ? null : List.copyOf(lines);
  }
}
