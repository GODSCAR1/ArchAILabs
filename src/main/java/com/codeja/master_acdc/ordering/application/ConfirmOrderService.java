package com.codeja.master_acdc.ordering.application;

import com.codeja.master_acdc.ordering.application.port.ConfirmOrderCommand;
import com.codeja.master_acdc.ordering.application.port.ConfirmOrderUseCase;
import com.codeja.master_acdc.ordering.application.port.OrderDetail;
import com.codeja.master_acdc.ordering.application.port.OrderPaymentPhasesUseCase;
import com.codeja.master_acdc.ordering.domain.exception.OrderNotFoundException;
import com.codeja.master_acdc.ordering.domain.exception.PaymentDeclinedException;
import com.codeja.master_acdc.ordering.domain.exception.PaymentTimeoutException;
import com.codeja.master_acdc.ordering.domain.exception.PaymentUnavailableException;
import com.codeja.master_acdc.ordering.domain.model.Order;
import com.codeja.master_acdc.ordering.domain.model.PaymentResult;
import com.codeja.master_acdc.ordering.domain.port.OrderAmountCalculator;
import com.codeja.master_acdc.ordering.domain.port.OrderPayments;
import com.codeja.master_acdc.ordering.domain.port.OrderRepository;
import com.codeja.master_acdc.ordering.domain.port.PaymentGateway;
import java.util.UUID;

public final class ConfirmOrderService implements ConfirmOrderUseCase {
  private final OrderRepository orders;
  private final OrderPayments payments;
  private final OrderAmountCalculator amounts;
  private final PaymentGateway gateway;
  private final OrderPaymentPhasesUseCase phases;

  public ConfirmOrderService(
      OrderRepository orders,
      OrderPayments payments,
      OrderAmountCalculator amounts,
      PaymentGateway gateway,
      OrderPaymentPhasesUseCase phases) {
    this.orders = orders;
    this.payments = payments;
    this.amounts = amounts;
    this.gateway = gateway;
    this.phases = phases;
  }

  @Override
  public OrderDetail confirm(ConfirmOrderCommand command) {
    UUID orderId = command.orderId();
    UUID customerId = command.customerId();
    Order order =
        orders
            .findByIdAndCustomerId(orderId, customerId)
            .orElseThrow(() -> new OrderNotFoundException(orderId));
    order.validateConfirmation();
    var amount =
        payments.fixedAmount(orderId, customerId).orElseGet(() -> amounts.calculate(order.lines()));
    var attempt = phases.start(command, amount);
    PaymentResult result;
    try {
      result = gateway.authorize(orderId, attempt);
    } catch (PaymentTimeoutException | PaymentUnavailableException ex) {
      phases.abandon(command, false);
      throw ex;
    }
    if (result == PaymentResult.DECLINED) {
      phases.abandon(command, true);
      throw new PaymentDeclinedException();
    }
    return phases.settle(command);
  }
}
