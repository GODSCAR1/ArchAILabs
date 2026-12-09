package com.codeja.master_acdc.payments.infrastructure.config;

import com.codeja.master_acdc.payments.application.port.PaymentDetail;
import com.codeja.master_acdc.payments.application.port.RefundPaymentCommand;
import com.codeja.master_acdc.payments.application.port.RefundPaymentUseCase;
import org.springframework.transaction.support.TransactionTemplate;

/** Abre la transacción local del comando de anulación; el servicio no conoce transacciones. */
final class TransactionalRefundPayment implements RefundPaymentUseCase {
  private final RefundPaymentUseCase delegate;
  private final TransactionTemplate transactions;

  TransactionalRefundPayment(RefundPaymentUseCase delegate, TransactionTemplate transactions) {
    this.delegate = delegate;
    this.transactions = transactions;
  }

  @Override
  public PaymentDetail refund(RefundPaymentCommand command) {
    return transactions.execute(status -> delegate.refund(command));
  }
}
