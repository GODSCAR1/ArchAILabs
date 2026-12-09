package com.codeja.master_acdc.ordering.infrastructure.config;

import com.codeja.master_acdc.ordering.application.port.CheckoutDetail;
import com.codeja.master_acdc.ordering.application.port.StartCheckoutCommand;
import com.codeja.master_acdc.ordering.application.port.StartCheckoutUseCase;
import org.springframework.transaction.support.TransactionTemplate;

final class TransactionalStartCheckout implements StartCheckoutUseCase {
  private final StartCheckoutUseCase delegate;
  private final TransactionTemplate transactions;

  TransactionalStartCheckout(StartCheckoutUseCase delegate, TransactionTemplate transactions) {
    this.delegate = delegate;
    this.transactions = transactions;
  }

  @Override
  public CheckoutDetail start(StartCheckoutCommand command) {
    return transactions.execute(status -> delegate.start(command));
  }
}
