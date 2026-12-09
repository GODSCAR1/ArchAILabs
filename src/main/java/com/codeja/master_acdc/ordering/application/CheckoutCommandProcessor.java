package com.codeja.master_acdc.ordering.application;

import com.codeja.master_acdc.ordering.domain.checkout.CheckoutCommand;
import com.codeja.master_acdc.ordering.domain.checkout.CheckoutSaga;
import com.codeja.master_acdc.ordering.domain.checkout.CompensationStuck;
import com.codeja.master_acdc.ordering.domain.checkout.InvoiceRetryWarning;
import com.codeja.master_acdc.ordering.domain.checkout.OrderRejection;
import com.codeja.master_acdc.ordering.domain.event.OrderEvent;
import com.codeja.master_acdc.ordering.domain.exception.OrderNotFoundException;
import com.codeja.master_acdc.ordering.domain.model.Order;
import com.codeja.master_acdc.ordering.domain.model.OrderReadScope;
import com.codeja.master_acdc.ordering.domain.port.EnqueueCheckoutCommands;
import com.codeja.master_acdc.ordering.domain.port.OrderRepository;
import com.codeja.master_acdc.ordering.domain.port.PublishOrderEvents;
import com.codeja.master_acdc.ordering.domain.port.ReportCheckoutCompensationStuck;
import com.codeja.master_acdc.ordering.domain.port.ReportInvoiceRetryWarning;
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
  private final ReportInvoiceRetryWarning invoiceWarnings;

  public CheckoutCommandProcessor(
      OrderRepository orders,
      PublishOrderEvents events,
      EnqueueCheckoutCommands commands,
      ReportCheckoutCompensationStuck alerts,
      ReportInvoiceRetryWarning invoiceWarnings) {
    this.orders = orders;
    this.events = events;
    this.commands = commands;
    this.alerts = alerts;
    this.invoiceWarnings = invoiceWarnings;
  }

  public void apply(CheckoutSaga saga, List<CheckoutCommand> pending, Instant now) {
    List<CheckoutCommand> remote = new ArrayList<>();
    for (CheckoutCommand command : pending) {
      if (isRemote(command)) {
        remote.add(command);
      } else {
        applyLocal(command, saga, now);
      }
    }
    if (!remote.isEmpty()) {
      commands.enqueue(remote);
    }
  }

  private static boolean isRemote(CheckoutCommand command) {
    return command instanceof CheckoutCommand.ReserveStock
        || command instanceof CheckoutCommand.CapturePayment
        || command instanceof CheckoutCommand.RefundPayment
        || command instanceof CheckoutCommand.ReleaseStock
        || command instanceof CheckoutCommand.IssueInvoice;
  }

  private void applyLocal(CheckoutCommand command, CheckoutSaga saga, Instant now) {
    switch (command) {
      case CheckoutCommand.ConfirmOrder confirm -> confirm(confirm, now, saga.total());
      case CheckoutCommand.RejectOrder reject -> reject(reject, saga, now);
      case CheckoutCommand.AlertCompensationStuck alert -> alert(alert, saga);
      case CheckoutCommand.WarnInvoiceRetry warning -> warn(warning);
      case CheckoutCommand.ReserveStock ignored -> throw notLocal();
      case CheckoutCommand.CapturePayment ignored -> throw notLocal();
      case CheckoutCommand.RefundPayment ignored -> throw notLocal();
      case CheckoutCommand.ReleaseStock ignored -> throw notLocal();
      case CheckoutCommand.IssueInvoice ignored -> throw notLocal();
    }
  }

  private static IllegalArgumentException notLocal() {
    return new IllegalArgumentException("remote checkout command was classified as local");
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

  private void warn(CheckoutCommand.WarnInvoiceRetry command) {
    invoiceWarnings.report(new InvoiceRetryWarning(command.sagaId(), command.orderId()));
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
