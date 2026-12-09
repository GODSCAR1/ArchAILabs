package com.codeja.master_acdc.ordering.application.port;

import java.util.UUID;

/** Consulta autoritativa de la vista de soporte. */
public interface GetOrderSupportUseCase {
  OrderSupportDetail get(UUID id);
}
