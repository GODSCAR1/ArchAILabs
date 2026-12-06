package com.codeja.master_acdc.ordering.infrastructure.config;

import com.codeja.master_acdc.ordering.application.port.HandleCheckoutReplyUseCase;
import com.codeja.master_acdc.ordering.domain.checkout.CheckoutReply;
import org.springframework.transaction.support.TransactionTemplate;

final class TransactionalHandleCheckoutReply implements HandleCheckoutReplyUseCase {
  private final HandleCheckoutReplyUseCase delegate;
  private final TransactionTemplate transactions;

  TransactionalHandleCheckoutReply(
      HandleCheckoutReplyUseCase delegate, TransactionTemplate transactions) {
    this.delegate = delegate;
    this.transactions = transactions;
  }

  @Override
  public void handle(CheckoutReply reply) {
    transactions.executeWithoutResult(status -> delegate.handle(reply));
  }
}
