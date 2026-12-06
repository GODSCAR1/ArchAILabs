package com.codeja.master_acdc.inventory.domain.model;

/**
 * Resultado histórico de un ReserveStock: sobrevive a la liberación y no se reevalúa al reponer
 * stock.
 */
public enum StockReservationOutcome {
  RESERVED,
  INSUFFICIENT_STOCK,
  UNKNOWN_PRODUCT,
  RESERVATION_CANCELLED
}
