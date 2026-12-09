package com.codeja.master_acdc.payments.domain.port;

import com.codeja.master_acdc.payments.domain.event.PaymentEvent;
import java.util.List;

/** Puerto de salida para encolar las respuestas del pago en su outbox. */
public interface PublishPaymentEvents {
  void publish(List<PaymentEvent> events);
}
