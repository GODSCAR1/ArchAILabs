package com.codeja.master_acdc.payments.application;

import com.codeja.master_acdc.payments.application.port.CapturePaymentCommand;
import com.codeja.master_acdc.payments.application.port.CapturePaymentUseCase;
import com.codeja.master_acdc.payments.application.port.PaymentDetail;
import com.codeja.master_acdc.payments.domain.event.PaymentEvent;
import com.codeja.master_acdc.payments.domain.model.Payment;
import com.codeja.master_acdc.payments.domain.port.PaymentGateway;
import com.codeja.master_acdc.payments.domain.port.PaymentRepository;
import com.codeja.master_acdc.payments.domain.port.PublishPaymentEvents;
import java.time.Clock;
import java.util.List;

/** Captura el importe fijado del checkout con idempotencia por saga y clave de pasarela. */
public final class CapturePaymentService implements CapturePaymentUseCase {
  private final PaymentRepository payments;
  private final PaymentGateway gateway;
  private final PublishPaymentEvents events;
  private final Clock clock;

  public CapturePaymentService(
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
  public PaymentDetail capture(CapturePaymentCommand command) {
    Payment payment =
        payments.saveWithLock(
            Payment.place(
                command.sagaId(), command.orderId(), command.total(), command.currency()));
    payment.fixCaptureAmount(command.orderId(), command.total(), command.currency());
    if (payment.needsGatewayCapture()) {
      payment.recordCapture(
          gateway.capture(command.sagaId(), command.total(), command.currency()), clock.instant());
    } else {
      payment.repeatCapture(clock.instant());
    }
    payments.save(payment);
    List<PaymentEvent> pending = payment.pullEvents();
    if (!pending.isEmpty()) {
      events.publish(pending);
    }
    return PaymentDetail.from(payment);
  }
}
