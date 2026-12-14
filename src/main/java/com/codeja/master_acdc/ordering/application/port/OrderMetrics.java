package com.codeja.master_acdc.ordering.application.port;

import com.codeja.master_acdc.ordering.application.PaymentMethod;
import com.codeja.master_acdc.ordering.domain.checkout.CheckoutFailureReason;
import java.time.Duration;

/** Puerto de salida de la telemetría de negocio del checkout (no es un registro durable). */
public interface OrderMetrics {

  /** Un cobro aceptado se aplicó a la SAGA antes de completarla. */
  void paid(PaymentMethod method);

  /** La SAGA entró en FAILED por un motivo de pago admitido. */
  void paymentRejected(PaymentMethod method, CheckoutFailureReason reason);

  /** La SAGA alcanzó COMPLETED o FAILED desde su creación persistida. */
  void checkoutFinished(PaymentMethod method, Duration duration);
}
