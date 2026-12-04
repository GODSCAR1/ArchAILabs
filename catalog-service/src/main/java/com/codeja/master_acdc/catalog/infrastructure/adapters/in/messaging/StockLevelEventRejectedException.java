package com.codeja.master_acdc.catalog.infrastructure.adapters.in.messaging;

/**
 * El evento de stock no se puede proyectar y no debe reintentarse (versión de contrato no
 * soportada, clave incongruente, campos nulos o fuera de rango): va a inventory.stock-levels-dlt
 * (ADR 0020).
 */
public class StockLevelEventRejectedException extends RuntimeException {

  public StockLevelEventRejectedException(String message) {
    super(message);
  }
}
