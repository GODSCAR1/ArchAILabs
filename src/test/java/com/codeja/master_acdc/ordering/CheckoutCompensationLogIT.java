package com.codeja.master_acdc.ordering;

import static com.codeja.master_acdc.ordering.OrderFixtures.NOW;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import ch.qos.logback.classic.Level;
import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
import com.codeja.master_acdc.IntegrationTest;
import com.codeja.master_acdc.ordering.application.CheckoutCommandProcessor;
import com.codeja.master_acdc.ordering.domain.checkout.CheckoutCommand;
import com.codeja.master_acdc.ordering.domain.checkout.CheckoutData;
import com.codeja.master_acdc.ordering.domain.checkout.CheckoutFailure;
import com.codeja.master_acdc.ordering.domain.checkout.CheckoutFailureReason;
import com.codeja.master_acdc.ordering.domain.checkout.CheckoutPolicy;
import com.codeja.master_acdc.ordering.domain.checkout.CheckoutProgress;
import com.codeja.master_acdc.ordering.domain.checkout.CheckoutSaga;
import com.codeja.master_acdc.ordering.domain.checkout.CheckoutSnapshot;
import com.codeja.master_acdc.ordering.domain.checkout.CheckoutState;
import com.codeja.master_acdc.ordering.domain.checkout.CompensationStep;
import com.codeja.master_acdc.ordering.domain.model.OrderLine;
import com.codeja.master_acdc.ordering.infrastructure.adapters.out.observability.CheckoutCompensationLogAdapter;
import java.math.BigDecimal;
import java.time.Duration;
import java.util.Currency;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

class CheckoutCompensationLogIT extends IntegrationTest {
  private static final UUID SAGA = UUID.fromString("11111111-1111-1111-1111-111111111111");
  private static final UUID ORDER = UUID.fromString("22222222-2222-2222-2222-222222222222");
  private static final UUID PRODUCT = UUID.fromString("33333333-3333-3333-3333-333333333333");
  private static final CheckoutPolicy POLICY =
      new CheckoutPolicy(
          Duration.ofSeconds(10),
          Duration.ofSeconds(30),
          Duration.ofSeconds(30),
          Duration.ofSeconds(10),
          Duration.ofSeconds(30));

  @Autowired private CheckoutCommandProcessor processor;
  @Autowired private PlatformTransactionManager manager;

  private final Logger logger =
      (Logger) LoggerFactory.getLogger(CheckoutCompensationLogAdapter.class);
  private final ListAppender<ILoggingEvent> capture = new ListAppender<>();

  @BeforeEach
  void attach() {
    capture.start();
    logger.addAppender(capture);
  }

  @AfterEach
  void detach() {
    logger.detachAppender(capture);
  }

  @Test
  @DisplayName("Atasco confirmado genera diagnóstico estructurado")
  void should_log_after_commit_when_compensation_is_stuck() {
    CheckoutSaga saga = stuck();

    new TransactionTemplate(manager)
        .executeWithoutResult(
            status ->
                processor.apply(
                    saga,
                    List.of(
                        new CheckoutCommand.AlertCompensationStuck(
                            SAGA, CompensationStep.RELEASE_STOCK)),
                    NOW));

    assertThat(capture.list)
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
    CheckoutSaga saga = stuck();

    assertThatThrownBy(
            () ->
                new TransactionTemplate(manager)
                    .executeWithoutResult(
                        status -> {
                          processor.apply(
                              saga,
                              List.of(
                                  new CheckoutCommand.AlertCompensationStuck(
                                      SAGA, CompensationStep.RELEASE_STOCK)),
                              NOW);
                          throw new IllegalStateException("rollback");
                        }))
        .isInstanceOf(IllegalStateException.class);

    assertThat(capture.list).isEmpty();
  }

  private static CheckoutSaga stuck() {
    CheckoutData data =
        new CheckoutData(
            SAGA,
            ORDER,
            List.of(new OrderLine(PRODUCT, 2)),
            new BigDecimal("25.30"),
            Currency.getInstance("EUR"));
    CheckoutProgress progress =
        new CheckoutProgress(
            CheckoutState.COMPENSATION_STUCK,
            Optional.empty(),
            3,
            CheckoutFailure.compensating(
                CheckoutFailureReason.PAYMENT_DECLINED, CompensationStep.RELEASE_STOCK),
            true);
    return CheckoutSaga.restore(new CheckoutSnapshot(data, POLICY, progress));
  }
}
