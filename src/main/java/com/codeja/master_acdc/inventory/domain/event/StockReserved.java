package com.codeja.master_acdc.inventory.domain.event;

import com.codeja.master_acdc.inventory.domain.exception.InvalidStockException;
import java.util.UUID;

/** Respuesta StockReserved: la reserva de la compra quedó hecha. */
public record StockReserved(UUID sagaId) implements StockReservationEvent {

  public StockReserved {
    if (sagaId == null) {
      throw new InvalidStockException("saga id must not be null");
    }
  }
}
