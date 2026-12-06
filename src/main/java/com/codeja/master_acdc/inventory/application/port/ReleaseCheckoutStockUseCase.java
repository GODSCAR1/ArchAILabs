package com.codeja.master_acdc.inventory.application.port;

import com.codeja.master_acdc.inventory.domain.event.StockReservationEvent;

/** Caso de uso: procesar un ReleaseStock de checkout (compensación, sin rechazo de negocio). */
public interface ReleaseCheckoutStockUseCase {

  StockReservationEvent release(ReleaseCheckoutStockCommand command);
}
