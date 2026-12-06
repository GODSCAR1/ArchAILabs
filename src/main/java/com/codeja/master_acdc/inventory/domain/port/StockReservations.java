package com.codeja.master_acdc.inventory.domain.port;

import com.codeja.master_acdc.inventory.domain.model.StockReservation;
import java.util.Optional;
import java.util.UUID;

/** Puerto de salida de las reservas durables de checkout. */
public interface StockReservations {

  /**
   * Carga la reserva de una compra con el bloqueo que serializa su acceso, incluso cuando aún no
   * existe fila. Abandona con una excepción de infraestructura si no consigue el bloqueo a tiempo.
   */
  Optional<StockReservation> findForUpdate(UUID sagaId);

  /** Persiste el estado y el resultado histórico de la reserva. */
  void save(StockReservation reservation);
}
