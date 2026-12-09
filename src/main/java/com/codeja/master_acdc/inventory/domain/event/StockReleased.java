package com.codeja.master_acdc.inventory.domain.event;

import com.codeja.master_acdc.inventory.domain.exception.InvalidStockException;
import java.util.UUID;

/** Respuesta StockReleased: la reserva de la compra quedó liberada. */
public record StockReleased(UUID sagaId) implements StockReservationEvent {

  public StockReleased {
    if (sagaId == null) {
      throw new InvalidStockException("saga id must not be null");
    }
  }
}
