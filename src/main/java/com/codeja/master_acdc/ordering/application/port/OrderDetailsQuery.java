package com.codeja.master_acdc.ordering.application.port;

import com.codeja.master_acdc.ordering.domain.model.OrderReadScope;
import java.util.Optional;
import java.util.UUID;

public interface OrderDetailsQuery {
  Optional<OrderDetailWithNames> findVisibleById(UUID id, OrderReadScope scope);

  /** Solo propiedad, nunca datos del detalle, para distinguir ajeno de proyección ausente. */
  Optional<UUID> findOwner(UUID id);
}
