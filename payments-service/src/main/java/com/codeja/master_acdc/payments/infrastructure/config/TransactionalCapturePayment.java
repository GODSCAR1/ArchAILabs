package com.codeja.master_acdc.payments.infrastructure.config;

import com.codeja.master_acdc.payments.application.port.CapturePaymentCommand;
import com.codeja.master_acdc.payments.application.port.CapturePaymentUseCase;
import com.codeja.master_acdc.payments.application.port.PaymentDetail;
import org.springframework.transaction.support.TransactionTemplate;

/** Abre la transacción local del comando de captura; el servicio no conoce transacciones. */
final class TransactionalCapturePayment implements CapturePaymentUseCase {
  private final CapturePaymentUseCase delegate;
  private final TransactionTemplate transactions;

  TransactionalCapturePayment(CapturePaymentUseCase delegate, TransactionTemplate transactions) {
    this.delegate = delegate;
    this.transactions = transactions;
  }

  @Override
  public PaymentDetail capture(CapturePaymentCommand command) {
    return transactions.execute(status -> delegate.capture(command));
  }
}
