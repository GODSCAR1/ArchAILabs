package com.codeja.master_acdc.ordering.infrastructure.adapters.out.observability;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import ch.qos.logback.classic.Level;
import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
import com.codeja.master_acdc.ordering.domain.checkout.CompensationStep;
import com.codeja.master_acdc.ordering.domain.checkout.CompensationStuck;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.slf4j.LoggerFactory;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;

class CheckoutCompensationLogAdapterTest {
  private static final UUID SAGA = UUID.fromString("11111111-1111-1111-1111-111111111111");
  private static final UUID ORDER = UUID.fromString("22222222-2222-2222-2222-222222222222");
  private static final CompensationStuck STUCK =
      new CompensationStuck(SAGA, ORDER, CompensationStep.RELEASE_STOCK, 3);

  private final CheckoutCompensationLogAdapter adapter = new CheckoutCompensationLogAdapter();
  private final Logger logger =
      (Logger) LoggerFactory.getLogger(CheckoutCompensationLogAdapter.class);
  private final ListAppender<ILoggingEvent> capture = new ListAppender<>();

  @BeforeEach
  void attachCapture() {
    capture.start();
    logger.addAppender(capture);
    TransactionSynchronizationManager.initSynchronization();
  }

  @AfterEach
  void detachCapture() {
    if (TransactionSynchronizationManager.isSynchronizationActive()) {
      TransactionSynchronizationManager.clearSynchronization();
    }
    logger.detachAppender(capture);
  }

  @Test
  @DisplayName("Atasco confirmado genera diagnóstico estructurado")
  void should_log_after_commit_when_transaction_confirms() {
    adapter.report(STUCK);

    assertThat(logged()).isEmpty();

    commit();

    assertThat(logged())
        .singleElement()
        .satisfies(
            event -> {
              assertThat(event.getLevel()).isEqualTo(Level.ERROR);
              assertThat(event.getFormattedMessage())
                  .contains(SAGA.toString(), ORDER.toString(), "RELEASE_STOCK", "3");
            });
  }

  @Test
  @DisplayName("Atasco revertido no genera alerta")
  void should_not_log_when_transaction_rolls_back() {
    adapter.report(STUCK);

    rollback();

    assertThat(logged()).isEmpty();
  }

  @Test
  void should_reject_report_when_there_is_no_active_transaction() {
    TransactionSynchronizationManager.clearSynchronization();

    assertThatThrownBy(() -> adapter.report(STUCK)).isInstanceOf(IllegalStateException.class);
  }

  private static void commit() {
    synchronizations().forEach(TransactionSynchronization::afterCommit);
  }

  private static void rollback() {
    synchronizations()
        .forEach(sync -> sync.afterCompletion(TransactionSynchronization.STATUS_ROLLED_BACK));
  }

  private static List<TransactionSynchronization> synchronizations() {
    return TransactionSynchronizationManager.getSynchronizations();
  }

  private List<ILoggingEvent> logged() {
    return capture.list;
  }
}
