package com.codeja.master_acdc.ordering.infrastructure.config;

import com.codeja.master_acdc.ordering.application.port.CheckoutDetail;
import com.codeja.master_acdc.ordering.application.port.RetryCheckoutCompensationUseCase;
import com.codeja.master_acdc.ordering.domain.exception.CheckoutConflictException;
import com.codeja.master_acdc.ordering.domain.exception.CheckoutUnavailableException;
import java.util.UUID;
import org.springframework.dao.DataAccessException;
import org.springframework.orm.ObjectOptimisticLockingFailureException;
import org.springframework.transaction.support.TransactionTemplate;

/** Una transacción para todo el relanzamiento; traduce conflictos y caídas de almacenamiento. */
final class TransactionalRetryCheckoutCompensation implements RetryCheckoutCompensationUseCase {
  private final RetryCheckoutCompensationUseCase delegate;
  private final TransactionTemplate transactions;

  TransactionalRetryCheckoutCompensation(
      RetryCheckoutCompensationUseCase delegate, TransactionTemplate transactions) {
    this.delegate = delegate;
    this.transactions = transactions;
  }

  @Override
  public CheckoutDetail retry(UUID orderId) {
    try {
      return transactions.execute(status -> delegate.retry(orderId));
    } catch (ObjectOptimisticLockingFailureException conflict) {
      throw new CheckoutConflictException("checkout progress changed concurrently", conflict);
    } catch (DataAccessException unavailable) {
      throw new CheckoutUnavailableException("checkout storage is unavailable", unavailable);
    }
  }
}
