package com.codeja.master_acdc.ordering.application.port;

import java.util.UUID;

public interface GetOrderDetailUseCase {
  OrderDetailWithNames get(UUID id);
}
