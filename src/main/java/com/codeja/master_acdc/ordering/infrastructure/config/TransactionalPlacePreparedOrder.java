package com.codeja.master_acdc.ordering.infrastructure.config;

import com.codeja.master_acdc.ordering.application.port.OrderDetail;
import com.codeja.master_acdc.ordering.application.port.PlacePreparedOrderUseCase;
import com.codeja.master_acdc.ordering.application.port.PreparedOrder;
import org.springframework.transaction.support.TransactionTemplate;

/** Pedido, evento, SAGA y primer comando comparten la transacción REQUIRED. */
final class TransactionalPlacePreparedOrder implements PlacePreparedOrderUseCase {
  private final PlacePreparedOrderUseCase delegate;
  private final TransactionTemplate transactions;

  TransactionalPlacePreparedOrder(
      PlacePreparedOrderUseCase delegate, TransactionTemplate transactions) {
    this.delegate = delegate;
    this.transactions = transactions;
  }

  @Override
  public OrderDetail create(PreparedOrder command) {
    return transactions.execute(status -> delegate.create(command));
  }
}
