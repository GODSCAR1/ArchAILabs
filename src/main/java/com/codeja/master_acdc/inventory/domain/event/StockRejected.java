package com.codeja.master_acdc.inventory.domain.event;

import com.codeja.master_acdc.inventory.domain.exception.InvalidStockException;
import com.codeja.master_acdc.inventory.domain.model.StockRejectionReason;
import java.util.UUID;

/** Respuesta StockRejected: la reserva no se hizo, con su motivo. */
public record StockRejected(UUID sagaId, StockRejectionReason reason)
    implements StockReservationEvent {

  public StockRejected {
    if (sagaId == null) {
      throw new InvalidStockException("saga id must not be null");
    }
    if (reason == null) {
      throw new InvalidStockException("rejection reason must not be null");
    }
  }
}
