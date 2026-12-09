package com.codeja.master_acdc.ordering.infrastructure.adapters.out.observability;

import com.codeja.master_acdc.ordering.domain.checkout.InvoiceRetryWarning;
import com.codeja.master_acdc.ordering.domain.port.ReportInvoiceRetryWarning;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;

/**
 * Aviso de reintentos de factura: log WARN estructurado solo después del commit. El snapshot
 * ISSUING_INVOICE es la fuente durable; perder el log no pierde el reintento.
 */
public final class InvoiceRetryWarningLogAdapter implements ReportInvoiceRetryWarning {
  private static final Logger LOG = LoggerFactory.getLogger(InvoiceRetryWarningLogAdapter.class);

  @Override
  public void report(InvoiceRetryWarning warning) {
    if (!TransactionSynchronizationManager.isSynchronizationActive()) {
      throw new IllegalStateException("invoice retry warning requires an active transaction");
    }
    TransactionSynchronizationManager.registerSynchronization(
        new TransactionSynchronization() {
          @Override
          public void afterCommit() {
            log(warning);
          }
        });
  }

  private static void log(InvoiceRetryWarning warning) {
    LOG.warn(
        "checkout invoice retry warned sagaId={} orderId={}", warning.sagaId(), warning.orderId());
  }
}
