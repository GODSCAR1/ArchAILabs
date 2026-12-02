package com.codeja.master_acdc.ordering.application.port;

import com.codeja.master_acdc.ordering.domain.model.OrderReadScope;
import java.util.UUID;

public interface GetOrderDetailUseCase {
  OrderDetailWithNames get(UUID id, OrderReadScope scope, String minVersion);
}
