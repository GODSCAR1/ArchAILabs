package com.codeja.master_acdc.ordering.application.port;

import java.util.List;
import java.util.UUID;

/** Caso de uso que dispara los vencimientos de las compras orquestadas. */
public interface HandleCheckoutTimeoutUseCase {

  /** Identificadores vencidos en el instante actual, en lote acotado y orden estable. */
  List<UUID> findOverdue();

  /** Reclama, aplica y confirma el vencimiento de una compra; sin efectos si ya no vence. */
  void handle(UUID sagaId);
}
