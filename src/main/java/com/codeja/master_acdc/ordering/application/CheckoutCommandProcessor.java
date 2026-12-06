package com.codeja.master_acdc.ordering.application;

import com.codeja.master_acdc.ordering.domain.checkout.CheckoutCommand;
import com.codeja.master_acdc.ordering.domain.checkout.CheckoutSaga;
import com.codeja.master_acdc.ordering.domain.checkout.CompensationStuck;
import com.codeja.master_acdc.ordering.domain.checkout.OrderRejection;
import com.codeja.master_acdc.ordering.domain.event.OrderEvent;
import com.codeja.master_acdc.ordering.domain.exception.OrderNotFoundException;
import com.codeja.master_acdc.ordering.domain.model.Order;
import com.codeja.master_acdc.ordering.domain.model.OrderReadScope;
import com.codeja.master_acdc.ordering.domain.port.EnqueueCheckoutCommands;
import com.codeja.master_acdc.ordering.domain.port.OrderRepository;
import com.codeja.master_acdc.ordering.domain.port.PublishOrderEvents;
import com.codeja.master_acdc.ordering.domain.port.ReportCheckoutCompensationStuck;
import java.math.BigDecimal;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

/** Aplica los comandos que emite la SAGA: efectos locales en el pedido y mensajes remotos. */
public final class CheckoutCommandProcessor {
  private final OrderRepository orders;
  private final PublishOrderEvents events;
  private final EnqueueCheckoutCommands commands;
  private final ReportCheckoutCompensationStuck alerts;

  public CheckoutCommandProcessor(
      OrderRepository orders,
      PublishOrderEvents events,
      EnqueueCheckoutCommands commands,
      ReportCheckoutCompensationStuck alerts) {
    this.orders = orders;
    this.events = events;
    this.commands = commands;
    this.alerts = alerts;
  }

  public void apply(CheckoutSaga saga, List<CheckoutCommand> pending, Instant now) {
    List<CheckoutCommand> remote = new ArrayList<>();
    for (CheckoutCommand command : pending) {
      switch (command) {
        case CheckoutCommand.ConfirmOrder confirm -> confirm(confirm, now, saga.total());
        case CheckoutCommand.RejectOrder reject -> reject(reject, saga, now);
        case CheckoutCommand.AlertCompensationStuck alert -> alert(alert, saga);
        case CheckoutCommand.ReserveStock ignored -> remote.add(command);
        case CheckoutCommand.CapturePayment ignored -> remote.add(command);
        case CheckoutCommand.RefundPayment ignored -> remote.add(command);
        case CheckoutCommand.ReleaseStock ignored -> remote.add(command);
      }
    }
    if (!remote.isEmpty()) {
      commands.enqueue(remote);
    }
  }

  private void confirm(CheckoutCommand.ConfirmOrder command, Instant now, BigDecimal total) {
    Order order = load(command.orderId());
    order.confirmCheckout(now, total);
    orders.confirmCheckoutIfPending(order.id(), order.version());
    publish(order);
  }

  private void reject(CheckoutCommand.RejectOrder command, CheckoutSaga saga, Instant now) {
    Order order = load(command.orderId());
    order.rejectCheckout(now, new OrderRejection(saga.sagaId(), command.reason()));
    orders.rejectIfPending(order.id(), order.version());
    publish(order);
  }

  private void alert(CheckoutCommand.AlertCompensationStuck command, CheckoutSaga saga) {
    alerts.report(
        new CompensationStuck(saga.sagaId(), saga.orderId(), command.step(), saga.retries()));
  }

  private Order load(UUID orderId) {
    return orders
        .findVisibleById(orderId, OrderReadScope.Global.INSTANCE)
        .orElseThrow(() -> new OrderNotFoundException(orderId));
  }

  private void publish(Order order) {
    List<OrderEvent> pending = order.pullEvents();
    if (!pending.isEmpty()) {
      events.publish(pending);
    }
  }
}
