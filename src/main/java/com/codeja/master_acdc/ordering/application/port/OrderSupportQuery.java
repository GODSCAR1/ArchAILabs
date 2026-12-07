package com.codeja.master_acdc.ordering.application.port;

import java.util.Optional;
import java.util.UUID;

/** Puerto de consulta de la vista de soporte; nunca lee el estado de escritura. */
public interface OrderSupportQuery {
  Optional<OrderSupportDetail> findById(UUID id);
}
