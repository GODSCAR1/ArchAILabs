package com.codeja.master_acdc.ordering.infrastructure.config;

import com.codeja.master_acdc.ordering.application.port.OrderProjectionBatch;
import com.codeja.master_acdc.ordering.application.port.OrderProjectionControl;
import com.codeja.master_acdc.ordering.application.port.OrderProjectionProcessor;
import org.springframework.transaction.support.TransactionTemplate;

final class TransactionalOrderProjectionBatch implements OrderProjectionBatch {
  private final OrderProjectionProcessor processor;
  private final TransactionTemplate transactions;
  private final OrderProjectionControl control;

  TransactionalOrderProjectionBatch(
      OrderProjectionProcessor processor,
      TransactionTemplate transactions,
      OrderProjectionControl control) {
    this.processor = processor;
    this.transactions = transactions;
    this.control = control;
  }

  @Override
  public void run() {
    control.execute(() -> transactions.executeWithoutResult(status -> processor.process()));
  }
}
