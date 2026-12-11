package com.codeja.master_acdc.ordering.application;

import com.codeja.master_acdc.ordering.application.port.OrderDetail;
import com.codeja.master_acdc.ordering.application.port.RefundOrderCommand;
import com.codeja.master_acdc.ordering.application.port.RefundOrderUseCase;
import com.codeja.master_acdc.ordering.domain.exception.OrderNotFoundException;
import com.codeja.master_acdc.ordering.domain.exception.OrderNotRefundableException;
import com.codeja.master_acdc.ordering.domain.model.Order;
import com.codeja.master_acdc.ordering.domain.model.OrderReadScope;
import com.codeja.master_acdc.ordering.domain.port.OrderRepository;
import com.codeja.master_acdc.ordering.domain.port.PublishOrderEvents;
import java.time.Clock;
import java.util.UUID;

public class RefundOrderService implements RefundOrderUseCase {
  private final OrderRepository orders;
  private final PublishOrderEvents events;
  private final Clock clock;

  public RefundOrderService(OrderRepository orders, PublishOrderEvents events, Clock clock) {
    this.orders = orders;
    this.events = events;
    this.clock = clock;
  }

  @Override
  public OrderDetail refund(RefundOrderCommand command) {
    UUID orderId = command.orderId();
    Order order =
        orders
            .findVisibleById(orderId, OrderReadScope.Global.INSTANCE)
            .orElseThrow(() -> new OrderNotFoundException(orderId));
    order.refund(clock.instant());
    if (!orders.refundIfRefundable(orderId, order.version())) {
      throw new OrderNotRefundableException(orderId);
    }
    var pending = order.pullEvents();
    if (!pending.isEmpty()) {
      events.publish(pending);
    }
    return new OrderDetail(order.id(), order.status(), order.lines(), order.version(), false);
  }
}
