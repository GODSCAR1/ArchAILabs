package com.codeja.master_acdc.inventory.application.port;

import com.codeja.master_acdc.inventory.domain.event.StockReservationEvent;

/** Caso de uso: procesar un ReserveStock de checkout y responder siempre. */
public interface ReserveCheckoutStockUseCase {

  StockReservationEvent reserve(ReserveCheckoutStockCommand command);
}
