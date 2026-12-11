package com.codeja.master_acdc.payments.application;

import com.codeja.master_acdc.payments.application.port.PaymentDetail;
import com.codeja.master_acdc.payments.application.port.RefundPaymentCommand;
import com.codeja.master_acdc.payments.application.port.RefundStart;
import com.codeja.master_acdc.payments.domain.event.PaymentEvent;
import com.codeja.master_acdc.payments.domain.exception.InvalidPaymentException;
import com.codeja.master_acdc.payments.domain.model.Payment;
import com.codeja.master_acdc.payments.domain.port.PaymentRepository;
import com.codeja.master_acdc.payments.domain.port.PublishPaymentEvents;
import java.math.BigDecimal;
import java.time.Clock;
import java.util.List;

/** Anula el pago de una saga; es idempotente, conmutativo y nunca rechaza por negocio. */
public final class RefundPaymentService {
  private final PaymentRepository payments;
  private final PublishPaymentEvents events;
  private final Clock clock;

  public RefundPaymentService(
      PaymentRepository payments, PublishPaymentEvents events, Clock clock) {
    this.payments = payments;
    this.events = events;
    this.clock = clock;
  }

  /** Transacción 1: fija la devolución en curso solo si hubo un cobro que devolver. */
  public RefundStart start(RefundPaymentCommand command) {
    Payment payment = lock(command);
    if (payment.startRefund()) {
      payments.save(payment);
      return new RefundStart(PaymentDetail.from(payment), true, total(payment), currency(payment));
    }
    payment.refund(command.orderId(), clock.instant());
    finish(payment);
    return new RefundStart(PaymentDetail.from(payment), false, null, null);
  }

  /** Transacción 2: confirma la devolución y encola la respuesta. */
  public PaymentDetail complete(RefundPaymentCommand command) {
    Payment payment = lock(command);
    payment.refund(command.orderId(), clock.instant());
    finish(payment);
    return PaymentDetail.from(payment);
  }

  private Payment lock(RefundPaymentCommand command) {
    Payment payment =
        payments.saveWithLock(Payment.place(command.sagaId(), command.orderId(), null, null));
    payment.validateOrder(command.orderId());
    return payment;
  }

  private void finish(Payment payment) {
    payments.save(payment);
    List<PaymentEvent> pending = payment.pullEvents();
    if (!pending.isEmpty()) {
      events.publish(pending);
    }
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
