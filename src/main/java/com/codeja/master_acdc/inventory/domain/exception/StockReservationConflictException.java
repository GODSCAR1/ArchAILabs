package com.codeja.master_acdc.inventory.domain.exception;

import java.util.UUID;

/**
 * Señala que un comando contradice la identidad o las líneas ya conocidas de la reserva. La
 * frontera de mensajes lo trata como veneno.
 */
public class StockReservationConflictException extends RuntimeException {

  public StockReservationConflictException(UUID sagaId) {
    super("stock reservation conflict for saga: " + sagaId);
  }
}
