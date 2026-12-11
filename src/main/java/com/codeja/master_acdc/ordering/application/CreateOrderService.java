package com.codeja.master_acdc.ordering.application;

import com.codeja.master_acdc.ordering.application.port.OrderDetail;
import com.codeja.master_acdc.ordering.application.port.PlacePreparedOrderUseCase;
import com.codeja.master_acdc.ordering.application.port.PreparedOrder;
import com.codeja.master_acdc.ordering.application.port.StartCheckoutCommand;
import com.codeja.master_acdc.ordering.application.port.StartCheckoutUseCase;
import com.codeja.master_acdc.ordering.domain.model.Order;
import com.codeja.master_acdc.ordering.domain.port.OrderRepository;
import com.codeja.master_acdc.ordering.domain.port.PublishOrderEvents;

public class CreateOrderService implements PlacePreparedOrderUseCase {

  private final OrderRepository orderRepository;
  private final StartCheckoutUseCase checkout;
  private final PublishOrderEvents events;

  public CreateOrderService(
      OrderRepository orderRepository, StartCheckoutUseCase checkout, PublishOrderEvents events) {
    this.orderRepository = orderRepository;
    this.checkout = checkout;
    this.events = events;
  }

  @Override
  public OrderDetail create(PreparedOrder command) {
    Order order = Order.place(command.customerId(), command.lines(), command.creation());
    orderRepository.save(order);
    var pending = order.pullEvents();
    if (!pending.isEmpty()) {
      events.publish(pending);
    }
    checkout.start(
        new StartCheckoutCommand(order.id(), order.id(), command.total(), command.currency()));
    return new OrderDetail(
        order.id(), order.status(), order.lines(), order.version(), command.pricesFromCache());
  }
}
