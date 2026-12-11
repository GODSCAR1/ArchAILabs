package com.codeja.master_acdc.payments.application;

import com.codeja.master_acdc.payments.application.port.CapturePaymentCommand;
import com.codeja.master_acdc.payments.application.port.CaptureStart;
import com.codeja.master_acdc.payments.application.port.PaymentDetail;
import com.codeja.master_acdc.payments.domain.event.PaymentEvent;
import com.codeja.master_acdc.payments.domain.model.CaptureOutcome;
import com.codeja.master_acdc.payments.domain.model.Payment;
import com.codeja.master_acdc.payments.domain.port.PaymentRepository;
import com.codeja.master_acdc.payments.domain.port.PublishPaymentEvents;
import java.time.Clock;
import java.util.List;

/** Captura el importe fijado del checkout con idempotencia por saga y clave de pasarela. */
public final class CapturePaymentService {
  private final PaymentRepository payments;
  private final PublishPaymentEvents events;
  private final Clock clock;

  public CapturePaymentService(
      PaymentRepository payments, PublishPaymentEvents events, Clock clock) {
    this.payments = payments;
    this.events = events;
    this.clock = clock;
  }

  /** Transacción 1: fija el pago en captura en curso o repite la respuesta ya resuelta. */
  public CaptureStart start(CapturePaymentCommand command) {
    Payment payment = lock(command);
    if (!payment.startCapture()) {
      payment.repeatCapture(clock.instant());
      finish(payment);
      return new CaptureStart(PaymentDetail.from(payment), false);
    }
    payments.save(payment);
    return new CaptureStart(PaymentDetail.from(payment), true);
  }

  /** Transacción 2: registra el resultado de la pasarela y encola la respuesta. */
  public PaymentDetail complete(CapturePaymentCommand command, CaptureOutcome outcome) {
    Payment payment = lock(command);
    payment.recordCapture(outcome, clock.instant());
    finish(payment);
    return PaymentDetail.from(payment);
  }

  private Payment lock(CapturePaymentCommand command) {
    Payment payment =
        payments.saveWithLock(
            Payment.place(
                command.sagaId(), command.orderId(), command.total(), command.currency()));
    payment.fixCaptureAmount(command.orderId(), command.total(), command.currency());
    return payment;
  }

  private void finish(Payment payment) {
    payments.save(payment);
    List<PaymentEvent> pending = payment.pullEvents();
    if (!pending.isEmpty()) {
      events.publish(pending);
    }
  }
}
