package com.codeja.master_acdc.inventory.domain.port;

import com.codeja.master_acdc.inventory.domain.event.StockReservationEvent;
import java.util.List;

/** Puerto de salida que registra las respuestas producidas por el agregado de reservas. */
public interface PublishStockReservationEvents {

  /** Registra una respuesta durable por cada evento recibido. */
  void publish(List<StockReservationEvent> events);
}
