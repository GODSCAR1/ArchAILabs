package com.codeja.master_acdc.ordering.infrastructure.adapters.out.observability;

import com.codeja.master_acdc.ordering.domain.checkout.CompensationStuck;
import com.codeja.master_acdc.ordering.domain.port.ReportCheckoutCompensationStuck;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;

/**
 * Diagnóstico de una compensación atascada: log ERROR estructurado solo después del commit. El
 * snapshot COMPENSATION_STUCK es la fuente durable; perder el log no pierde el atasco.
 */
public final class CheckoutCompensationLogAdapter implements ReportCheckoutCompensationStuck {
  private static final Logger LOG = LoggerFactory.getLogger(CheckoutCompensationLogAdapter.class);

  @Override
  public void report(CompensationStuck stuck) {
    if (!TransactionSynchronizationManager.isSynchronizationActive()) {
      throw new IllegalStateException("checkout compensation alert requires an active transaction");
    }
    TransactionSynchronizationManager.registerSynchronization(
        new TransactionSynchronization() {
          @Override
          public void afterCommit() {
            log(stuck);
          }
        });
  }

  private static void log(CompensationStuck stuck) {
    LOG.error(
        "checkout compensation stuck sagaId={} orderId={} step={} retries={}",
        stuck.sagaId(),
        stuck.orderId(),
        stuck.step(),
        stuck.retries());
  }
}
