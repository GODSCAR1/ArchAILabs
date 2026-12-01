package com.codeja.master_acdc.ordering.application;

import com.codeja.master_acdc.ordering.application.port.GetOrderDetailUseCase;
import com.codeja.master_acdc.ordering.application.port.GetOrderUseCase;
import com.codeja.master_acdc.ordering.application.port.OrderDetailWithNames;
import com.codeja.master_acdc.ordering.domain.model.OrderLine;
import com.codeja.master_acdc.ordering.domain.model.OrderReadScope;
import com.codeja.master_acdc.ordering.domain.port.FindProductNames;
import java.util.Map;
import java.util.UUID;

public final class GetOrderDetailService implements GetOrderDetailUseCase {
  private final GetOrderUseCase orders;
  private final FindProductNames products;

  public GetOrderDetailService(GetOrderUseCase orders, FindProductNames products) {
    this.orders = orders;
    this.products = products;
  }

  @Override
  public OrderDetailWithNames get(UUID id) {
    var order = orders.get(id, OrderReadScope.None.INSTANCE);
    var names =
        products.findByIds(order.lines().stream().map(OrderLine::productId).distinct().toList());
    return new OrderDetailWithNames(order, names.isPresent(), names.orElseGet(Map::of));
  }
}
