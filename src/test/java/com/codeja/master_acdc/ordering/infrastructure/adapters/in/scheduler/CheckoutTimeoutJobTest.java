package com.codeja.master_acdc.ordering.infrastructure.adapters.in.scheduler;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import ch.qos.logback.classic.Level;
import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
import com.codeja.master_acdc.ordering.application.port.HandleCheckoutTimeoutUseCase;
import com.codeja.master_acdc.ordering.domain.exception.InvalidCheckoutException;
import java.time.DateTimeException;
import java.util.List;
import java.util.UUID;
import java.util.stream.Stream;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
import org.mockito.InOrder;
import org.slf4j.LoggerFactory;
import org.springframework.dao.DataAccessResourceFailureException;
import org.springframework.transaction.TransactionSystemException;
import tools.jackson.core.JacksonException;
import tools.jackson.core.exc.StreamConstraintsException;

class CheckoutTimeoutJobTest {
  private static final UUID FIRST = UUID.fromString("11111111-1111-1111-1111-111111111111");
  private static final UUID SECOND = UUID.fromString("22222222-2222-2222-2222-222222222222");

  private final HandleCheckoutTimeoutUseCase timeouts = mock(HandleCheckoutTimeoutUseCase.class);
  private final CheckoutTimeoutJob job = new CheckoutTimeoutJob(timeouts);
  private final Logger logger = (Logger) LoggerFactory.getLogger(CheckoutTimeoutJob.class);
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
  @DisplayName("Una pasada sin candidatas no hace nada")
  void should_do_nothing_when_batch_is_empty() {
    when(timeouts.findOverdue()).thenReturn(List.of());

    job.runOnce();

    verify(timeouts, never()).handle(org.mockito.ArgumentMatchers.any());
  }

  @Test
  @DisplayName("Una pasada trata cada candidata en orden")
  void should_handle_each_candidate_when_batch_has_them() {
    when(timeouts.findOverdue()).thenReturn(List.of(FIRST, SECOND));

    job.runOnce();

    InOrder order = inOrder(timeouts);
    order.verify(timeouts).handle(FIRST);
    order.verify(timeouts).handle(SECOND);
  }

  @ParameterizedTest(name = "{0}")
  @MethodSource("recoverableFailures")
  @DisplayName("Un fallo concreto no detiene las demás compras")
  void should_continue_with_next_candidate_when_one_failure_is_recoverable(
      String name, RuntimeException failure) {
    when(timeouts.findOverdue()).thenReturn(List.of(FIRST, SECOND));
    doThrow(failure).when(timeouts).handle(FIRST);

    job.runOnce();

    verify(timeouts).handle(FIRST);
    verify(timeouts).handle(SECOND);
    assertThat(capture.list).singleElement().satisfies(this::assertSanitized);
  }

  @Test
  @DisplayName("El diagnóstico no incluye datos del fallo")
  void should_log_only_saga_and_category_when_a_candidate_fails() {
    when(timeouts.findOverdue()).thenReturn(List.of(FIRST));
    doThrow(new DataAccessResourceFailureException("secret-payload-marker"))
        .when(timeouts)
        .handle(FIRST);

    job.runOnce();

    assertThat(capture.list).singleElement().satisfies(this::assertSanitized);
    assertThat(capture.list.getFirst().getFormattedMessage())
        .doesNotContain("secret-payload-marker")
        .contains(FIRST.toString(), "DataAccessResourceFailureException");
  }

  @Test
  @DisplayName("El fallo de la búsqueda impide la pasada")
  void should_propagate_failure_when_finding_candidates_fails() {
    when(timeouts.findOverdue()).thenThrow(new IllegalStateException("query failed"));

    assertThatThrownBy(() -> job.runOnce()).isInstanceOf(IllegalStateException.class);

    verify(timeouts, never()).handle(org.mockito.ArgumentMatchers.any());
  }

  private void assertSanitized(ILoggingEvent event) {
    assertThat(event.getLevel()).isEqualTo(Level.WARN);
    assertThat(event.getFormattedMessage())
        .contains(FIRST.toString())
        .doesNotContain("secret", "private-marker");
  }

  private static Stream<Arguments> recoverableFailures() {
    return Stream.of(
        Arguments.of("persistencia", new DataAccessResourceFailureException("private-marker")),
        Arguments.of("transacción", new TransactionSystemException("private-marker")),
        Arguments.of("checkout inválido", new InvalidCheckoutException("private-marker")),
        Arguments.of("argumento inválido", new IllegalArgumentException("private-marker")),
        Arguments.of("fecha inválida", new DateTimeException("private-marker")),
        Arguments.of("serialización", jacksonFailure()),
        Arguments.of("estado inválido", new IllegalStateException("private-marker")));
  }

  private static JacksonException jacksonFailure() {
    return new StreamConstraintsException("private-marker");
  }
}
