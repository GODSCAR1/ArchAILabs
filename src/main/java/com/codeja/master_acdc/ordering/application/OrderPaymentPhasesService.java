package com.codeja.master_acdc.ordering.application;

import com.codeja.master_acdc.ordering.application.port.ConfirmOrderCommand;
import com.codeja.master_acdc.ordering.application.port.OrderDetail;
import com.codeja.master_acdc.ordering.application.port.OrderPaymentPhasesUseCase;
import com.codeja.master_acdc.ordering.domain.exception.OrderNotConfirmableException;
import com.codeja.master_acdc.ordering.domain.exception.PaymentPriceUnavailableException;
import com.codeja.master_acdc.ordering.domain.model.Order;
import com.codeja.master_acdc.ordering.domain.model.PaymentAttempt;
import com.codeja.master_acdc.ordering.domain.port.OrderPayments;
import com.codeja.master_acdc.ordering.domain.port.OrderRepository;
import com.codeja.master_acdc.ordering.domain.port.PublishOrderEvents;
import java.math.BigDecimal;
import java.time.Clock;

public final class OrderPaymentPhasesService implements OrderPaymentPhasesUseCase {
  private final OrderRepository orders;
  private final OrderPayments payments;
  private final PublishOrderEvents events;
  private final Clock clock;

  public OrderPaymentPhasesService(
      OrderRepository orders, OrderPayments payments, PublishOrderEvents events, Clock clock) {
    this.orders = orders;
    this.payments = payments;
    this.events = events;
    this.clock = clock;
  }

  @Override
  public PaymentAttempt start(ConfirmOrderCommand command, BigDecimal amount) {
    Order order = load(command);
    order.confirm(clock.instant());
    var attempt = payments.startAttempt(order, amount);
    publish(order);
    return attempt;
  }

  @Override
  public void abandon(ConfirmOrderCommand command, boolean declined) {
    Order order = load(command);
    order.abandonPayment(clock.instant());
    payments.abandonAttempt(order, declined);
    publish(order);
  }

  @Override
  public OrderDetail settle(ConfirmOrderCommand command) {
    Order order = load(command);
    BigDecimal fixedAmount =
        payments
            .fixedAmount(order.id(), command.customerId())
            .orElseThrow(PaymentPriceUnavailableException::new);
    order.registerPayment(clock.instant(), fixedAmount);
    payments.settle(order);
    publish(order);
    return new OrderDetail(order.id(), order.status(), order.lines(), order.version());
  }

  private Order load(ConfirmOrderCommand command) {
    return orders
        .findByIdAndCustomerId(command.orderId(), command.customerId())
        .orElseThrow(() -> new OrderNotConfirmableException(command.orderId()));
  }

  private void publish(Order order) {
    var pending = order.pullEvents();
    if (!pending.isEmpty()) {
      events.publish(pending);
    }
  }
}
