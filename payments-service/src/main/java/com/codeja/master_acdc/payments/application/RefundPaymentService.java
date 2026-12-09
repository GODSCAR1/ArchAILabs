package com.codeja.master_acdc.payments.application;

import com.codeja.master_acdc.payments.application.port.PaymentDetail;
import com.codeja.master_acdc.payments.application.port.RefundPaymentCommand;
import com.codeja.master_acdc.payments.application.port.RefundPaymentUseCase;
import com.codeja.master_acdc.payments.domain.event.PaymentEvent;
import com.codeja.master_acdc.payments.domain.exception.InvalidPaymentException;
import com.codeja.master_acdc.payments.domain.model.Payment;
import com.codeja.master_acdc.payments.domain.port.PaymentGateway;
import com.codeja.master_acdc.payments.domain.port.PaymentRepository;
import com.codeja.master_acdc.payments.domain.port.PublishPaymentEvents;
import java.math.BigDecimal;
import java.time.Clock;
import java.util.List;

/** Anula el pago de una saga; es idempotente, conmutativo y nunca rechaza por negocio. */
public final class RefundPaymentService implements RefundPaymentUseCase {
  private final PaymentRepository payments;
  private final PaymentGateway gateway;
  private final PublishPaymentEvents events;
  private final Clock clock;

  public RefundPaymentService(
      PaymentRepository payments,
      PaymentGateway gateway,
      PublishPaymentEvents events,
      Clock clock) {
    this.payments = payments;
    this.gateway = gateway;
    this.events = events;
    this.clock = clock;
  }

  @Override
  public PaymentDetail refund(RefundPaymentCommand command) {
    Payment payment =
        payments.saveWithLock(Payment.place(command.sagaId(), command.orderId(), null, null));
    payment.validateOrder(command.orderId());
    if (payment.needsGatewayRefund()) {
      gateway.refund(command.sagaId(), total(payment), currency(payment));
    }
    payment.refund(command.orderId(), clock.instant());
    payments.save(payment);
    List<PaymentEvent> pending = payment.pullEvents();
    if (!pending.isEmpty()) {
      events.publish(pending);
    }
    return PaymentDetail.from(payment);
  }

  private static BigDecimal total(Payment payment) {
    return payment
        .total()
        .orElseThrow(() -> new InvalidPaymentException("a charged payment requires its total"));
  }

  private static String currency(Payment payment) {
    return payment
        .currency()
        .orElseThrow(() -> new InvalidPaymentException("a charged payment requires its currency"));
  }
}
