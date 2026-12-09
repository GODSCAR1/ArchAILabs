package com.codeja.master_acdc.payments.application.port;

/** Caso de uso de anulación del pago de una saga. */
public interface RefundPaymentUseCase {
  PaymentDetail refund(RefundPaymentCommand command);
}
