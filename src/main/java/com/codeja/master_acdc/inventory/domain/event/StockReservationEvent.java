package com.codeja.master_acdc.inventory.domain.event;

import java.util.UUID;

/**
 * Respuesta de negocio que el agregado produce al procesar un comando de checkout. El adaptador de
 * persistencia la convierte en el sobre contractual.
 */
public sealed interface StockReservationEvent permits StockReserved, StockRejected, StockReleased {

  UUID sagaId();
}
