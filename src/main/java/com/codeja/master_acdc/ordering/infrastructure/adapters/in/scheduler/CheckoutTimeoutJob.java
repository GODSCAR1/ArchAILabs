package com.codeja.master_acdc.ordering.infrastructure.adapters.in.scheduler;

import com.codeja.master_acdc.ordering.application.port.HandleCheckoutTimeoutUseCase;
import com.codeja.master_acdc.ordering.domain.exception.InvalidCheckoutException;
import java.time.DateTimeException;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.dao.DataAccessException;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.transaction.TransactionException;
import tools.jackson.core.JacksonException;

/**
 * Pasada periódica de vencimientos: cada compra se procesa en su propia transacción y un fallo
 * concreto de una no impide continuar con las demás.
 */
public final class CheckoutTimeoutJob {
  private static final Logger LOG = LoggerFactory.getLogger(CheckoutTimeoutJob.class);

  private final HandleCheckoutTimeoutUseCase timeouts;

  public CheckoutTimeoutJob(HandleCheckoutTimeoutUseCase timeouts) {
    this.timeouts = timeouts;
  }

  @Scheduled(
      initialDelayString = "${shop.checkout.timeout-job.initial-delay:PT10S}",
      fixedDelayString = "${shop.checkout.timeout-job.poll-delay:PT1S}")
  public void runOnce() {
    for (UUID sagaId : timeouts.findOverdue()) {
      process(sagaId);
    }
  }

  private void process(UUID sagaId) {
    try {
      timeouts.handle(sagaId);
    } catch (DataAccessException
        | TransactionException
        | InvalidCheckoutException
        | IllegalArgumentException
        | DateTimeException
        | JacksonException
        | IllegalStateException failure) {
      LOG.warn(
          "checkout timeout failed sagaId={} failure={}",
          sagaId,
          failure.getClass().getSimpleName());
    }
  }
}
