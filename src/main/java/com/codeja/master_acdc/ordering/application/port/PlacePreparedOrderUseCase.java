package com.codeja.master_acdc.ordering.application.port;

public interface PlacePreparedOrderUseCase {
  OrderDetail create(PreparedOrder command);
}
