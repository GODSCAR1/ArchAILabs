package com.codeja.master_acdc.ordering.infrastructure.config;

import com.codeja.master_acdc.ordering.application.port.HandleCheckoutTimeoutUseCase;
import java.util.List;
import java.util.UUID;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * Una transacción independiente por compra vencida: la reclamación, el CAS y los comandos se
 * confirman o revierten juntos, aunque exista una transacción exterior.
 */
final class TransactionalHandleCheckoutTimeout implements HandleCheckoutTimeoutUseCase {
  private final HandleCheckoutTimeoutUseCase delegate;
  private final TransactionTemplate transactions;

  TransactionalHandleCheckoutTimeout(
      HandleCheckoutTimeoutUseCase delegate, TransactionTemplate transactions) {
    this.delegate = delegate;
    this.transactions = transactions;
  }

  @Override
  public List<UUID> findOverdue() {
    return delegate.findOverdue();
  }

  @Override
  public void handle(UUID sagaId) {
    transactions.executeWithoutResult(status -> delegate.handle(sagaId));
  }
}
