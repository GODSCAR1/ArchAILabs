package com.codeja.master_acdc.ordering.application;

import com.codeja.master_acdc.ordering.application.port.CreateOrderUseCase;
import com.codeja.master_acdc.ordering.application.port.OrderDetail;
import com.codeja.master_acdc.ordering.application.port.PlaceOrderCommand;
import com.codeja.master_acdc.ordering.application.port.PlacePreparedOrderUseCase;
import com.codeja.master_acdc.ordering.application.port.PreparedOrder;
import com.codeja.master_acdc.ordering.domain.model.Order;
import com.codeja.master_acdc.ordering.domain.model.OrderCreation;
import com.codeja.master_acdc.ordering.domain.model.OrderLine;
import com.codeja.master_acdc.ordering.domain.port.FindCustomerName;
import com.codeja.master_acdc.ordering.domain.port.FindProductNames;
import java.time.Clock;
import java.util.Map;

/** Captura datos remotos antes de entrar en la transacción de reserva y escritura. */
public final class PrepareOrderService implements CreateOrderUseCase {
  private final PlacePreparedOrderUseCase placement;
  private final FindProductNames products;
  private final FindCustomerName customers;
  private final Clock clock;

  public PrepareOrderService(
      PlacePreparedOrderUseCase placement,
      FindProductNames products,
      FindCustomerName customers,
      Clock clock) {
    this.placement = placement;
    this.products = products;
    this.customers = customers;
    this.clock = clock;
  }

  @Override
  public OrderDetail create(PlaceOrderCommand command) {
    var lines =
        command.lines().stream()
            .map(line -> new OrderLine(line.productId(), line.quantity()))
            .toList();
    Order.validatePlacement(command.customerId(), lines);
    var names =
        products.findByIds(lines.stream().map(OrderLine::productId).toList()).orElse(Map.of());
    var creation =
        new OrderCreation(
            customers.findById(command.customerId()).orElse(null), names, clock.instant());
    return placement.create(new PreparedOrder(command.customerId(), lines, creation));
  }
}
