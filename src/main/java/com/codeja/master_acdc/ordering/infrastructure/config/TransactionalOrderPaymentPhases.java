package com.codeja.master_acdc.ordering.infrastructure.config;

import com.codeja.master_acdc.ordering.application.port.ConfirmOrderCommand;
import com.codeja.master_acdc.ordering.application.port.OrderDetail;
import com.codeja.master_acdc.ordering.application.port.OrderPaymentPhasesUseCase;
import com.codeja.master_acdc.ordering.domain.model.PaymentAttempt;
import java.math.BigDecimal;
import org.springframework.transaction.support.TransactionTemplate;

final class TransactionalOrderPaymentPhases implements OrderPaymentPhasesUseCase {
  private final OrderPaymentPhasesUseCase delegate;
  private final TransactionTemplate transactions;

  TransactionalOrderPaymentPhases(
      OrderPaymentPhasesUseCase delegate, TransactionTemplate transactions) {
    this.delegate = delegate;
    this.transactions = transactions;
  }

  @Override
  public PaymentAttempt start(ConfirmOrderCommand command, BigDecimal amount) {
    return transactions.execute(status -> delegate.start(command, amount));
  }

  @Override
  public void abandon(ConfirmOrderCommand command, boolean declined) {
    transactions.executeWithoutResult(status -> delegate.abandon(command, declined));
  }

  @Override
  public OrderDetail settle(ConfirmOrderCommand command) {
    return transactions.execute(status -> delegate.settle(command));
  }
}
