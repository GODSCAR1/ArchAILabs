package com.codeja.master_acdc.ordering.application;

import static java.util.Comparator.comparing;

import com.codeja.master_acdc.ordering.application.port.OrderDetail;
import com.codeja.master_acdc.ordering.application.port.PlacePreparedOrderUseCase;
import com.codeja.master_acdc.ordering.application.port.PreparedOrder;
import com.codeja.master_acdc.ordering.domain.exception.InsufficientStockException;
import com.codeja.master_acdc.ordering.domain.exception.UnknownProductException;
import com.codeja.master_acdc.ordering.domain.model.Order;
import com.codeja.master_acdc.ordering.domain.model.OrderLine;
import com.codeja.master_acdc.ordering.domain.port.OrderRepository;
import com.codeja.master_acdc.ordering.domain.port.PublishOrderEvents;
import com.codeja.master_acdc.ordering.domain.port.StockReserver;
import java.util.List;

public class CreateOrderService implements PlacePreparedOrderUseCase {

  private final OrderRepository orderRepository;
  private final StockReserver stockReserver;
  private final PublishOrderEvents events;

  public CreateOrderService(
      OrderRepository orderRepository, StockReserver stockReserver, PublishOrderEvents events) {
    this.orderRepository = orderRepository;
    this.stockReserver = stockReserver;
    this.events = events;
  }

  @Override
  public OrderDetail create(PreparedOrder command) {
    Order order = Order.place(command.customerId(), command.lines(), command.creation());
    // Ordenar por producto alineado con inventario evita interbloqueos entre pedidos concurrentes.
    List<OrderLine> ordered =
        order.lines().stream().sorted(comparing(OrderLine::productId)).toList();

    // Expresión switch: el compilador exige cubrir todos los valores de ReservationOutcome.
    return switch (stockReserver.reserve(ordered)) {
      case RESERVED -> save(order);
      case INSUFFICIENT_STOCK -> throw new InsufficientStockException();
      case UNKNOWN_PRODUCT -> throw new UnknownProductException();
    };
  }

  private OrderDetail save(Order order) {
    orderRepository.save(order);
    var pending = order.pullEvents();
    if (!pending.isEmpty()) {
      events.publish(pending);
    }
    return new OrderDetail(order.id(), order.status(), order.lines(), order.version());
  }
}
