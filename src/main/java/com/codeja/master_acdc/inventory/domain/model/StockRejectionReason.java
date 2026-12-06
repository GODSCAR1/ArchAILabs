package com.codeja.master_acdc.inventory.domain.model;

/** Motivo de una respuesta StockRejected (contrato stock-rejected.v1). */
public enum StockRejectionReason {
  INSUFFICIENT_STOCK,
  UNKNOWN_PRODUCT,
  RESERVATION_CANCELLED
}
