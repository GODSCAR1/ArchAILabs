package com.codeja.master_acdc.ordering.application;

import com.codeja.master_acdc.ordering.application.port.GetOrderDetailUseCase;
import com.codeja.master_acdc.ordering.application.port.OrderDetailWithNames;
import com.codeja.master_acdc.ordering.application.port.OrderDetailsQuery;
import com.codeja.master_acdc.ordering.domain.exception.OrderNotFoundException;
import com.codeja.master_acdc.ordering.domain.model.OrderReadScope;
import java.util.UUID;

public final class GetOrderDetailService implements GetOrderDetailUseCase {
  private final OrderDetailsQuery orders;

  public GetOrderDetailService(OrderDetailsQuery orders) {
    this.orders = orders;
  }

  @Override
  public OrderDetailWithNames get(UUID id, OrderReadScope scope, String minVersion) {
    int minimum = minimumVersion(minVersion);
    if (id == null || scope == OrderReadScope.None.INSTANCE) {
      throw new OrderNotFoundException(id);
    }
    var detail = orders.findVisibleById(id, scope);
    if (detail.isPresent() && detail.get().metadata().version() >= minimum) {
      return detail.get();
    }
    if (minimum == 0 || isForeign(id, scope)) {
      throw new OrderNotFoundException(id);
    }
    throw new OrderProjectionPendingException();
  }

  private boolean isForeign(UUID id, OrderReadScope scope) {
    return scope instanceof OrderReadScope.Own own
        && orders.findOwner(id).filter(owner -> !owner.equals(own.customerId())).isPresent();
  }

  private static int minimumVersion(String value) {
    if (value == null) {
      return 0;
    }
    try {
      if (!value.matches("[0-9]+")) {
        throw new InvalidOrderMinVersionException();
      }
      int minimum = Integer.parseInt(value);
      if (minimum < 1) {
        throw new InvalidOrderMinVersionException();
      }
      return minimum;
    } catch (NumberFormatException invalid) {
      throw new InvalidOrderMinVersionException(invalid);
    }
  }
}
