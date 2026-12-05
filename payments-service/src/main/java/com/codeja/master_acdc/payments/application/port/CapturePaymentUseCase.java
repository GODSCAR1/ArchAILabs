package com.codeja.master_acdc.payments.application.port;

/** Caso de uso de captura del pago de una saga. */
public interface CapturePaymentUseCase {
  PaymentDetail capture(CapturePaymentCommand command);
}
