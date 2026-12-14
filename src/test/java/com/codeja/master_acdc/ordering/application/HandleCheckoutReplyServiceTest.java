package com.codeja.master_acdc.ordering.application;

import static com.codeja.master_acdc.ordering.OrderFixtures.NOW;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.argThat;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.same;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import com.codeja.master_acdc.ordering.application.port.OrderMetrics;
import com.codeja.master_acdc.ordering.domain.checkout.CheckoutCommand;
import com.codeja.master_acdc.ordering.domain.checkout.CheckoutData;
import com.codeja.master_acdc.ordering.domain.checkout.CheckoutFailureReason;
import com.codeja.master_acdc.ordering.domain.checkout.CheckoutPolicy;
import com.codeja.master_acdc.ordering.domain.checkout.CheckoutReply;
import com.codeja.master_acdc.ordering.domain.checkout.CheckoutSaga;
import com.codeja.master_acdc.ordering.domain.checkout.CheckoutState;
import com.codeja.master_acdc.ordering.domain.checkout.CheckoutTimeout;
import com.codeja.master_acdc.ordering.domain.checkout.StoredCheckoutSaga;
import com.codeja.master_acdc.ordering.domain.model.OrderLine;
import com.codeja.master_acdc.ordering.domain.port.CheckoutSagaStore;
import com.codeja.master_acdc.ordering.domain.port.PublishCheckoutEvents;
import java.math.BigDecimal;
import java.time.Duration;
import java.util.Currency;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import java.util.stream.Stream;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.EnumSource;
import org.junit.jupiter.params.provider.MethodSource;

class HandleCheckoutReplyServiceTest {
  private static final UUID SAGA = UUID.fromString("11111111-1111-1111-1111-111111111111");
  private static final UUID ORDER = UUID.fromString("22222222-2222-2222-2222-222222222222");
  private static final UUID PRODUCT = UUID.fromString("33333333-3333-3333-3333-333333333333");
  private static final Currency EUR = Currency.getInstance("EUR");
  private static final java.time.Instant CREATED = NOW.minusSeconds(90);
  private static final CheckoutPolicy POLICY =
      new CheckoutPolicy(
          Duration.ofSeconds(10),
          Duration.ofSeconds(30),
          Duration.ofSeconds(30),
          Duration.ofSeconds(10),
          Duration.ofSeconds(30));

  private final CheckoutSagaStore store = mock(CheckoutSagaStore.class);
  private final CheckoutCommandProcessor processor = mock(CheckoutCommandProcessor.class);
  private final PublishCheckoutEvents checkoutEvents = mock(PublishCheckoutEvents.class);
  private final OrderMetrics metrics = mock(OrderMetrics.class);
  private final HandleCheckoutReplyService service =
      new HandleCheckoutReplyService(
          store,
          processor,
          checkoutEvents,
          com.codeja.master_acdc.ordering.OrderFixtures.CLOCK,
          metrics);

  @ParameterizedTest(name = "{0}")
  @MethodSource("replies")
  @DisplayName("Ocho respuestas válidas alcanzan el coordinador")
  void should_apply_each_reply_when_it_is_valid(
      String name,
      CheckoutSaga saga,
      CheckoutReply reply,
      CheckoutState expectedState,
      List<CheckoutCommand> expectedCommands) {
    when(store.load(SAGA)).thenReturn(Optional.of(new StoredCheckoutSaga(saga, 7, CREATED)));

    service.handle(reply);

    assertThat(saga.state()).isEqualTo(expectedState);
    verify(store).save(same(saga), eq(7));
    verify(processor).apply(same(saga), eq(expectedCommands), eq(NOW));
  }

  @Test
  @DisplayName("Respuesta aceptada publica sus pasos con la versión confirmada")
  void should_publish_accepted_steps_when_reply_advances_the_saga() {
    CheckoutSaga saga = placed();
    saga.pullEvents();
    when(store.load(SAGA)).thenReturn(Optional.of(new StoredCheckoutSaga(saga, 1, CREATED)));
    when(store.save(same(saga), eq(1))).thenReturn(2);

    service.handle(new CheckoutReply.StockReserved(SAGA));

    verify(checkoutEvents)
        .publish(
            org.mockito.ArgumentMatchers.argThat(
                events ->
                    events.size() == 1
                        && events.getFirst()
                            instanceof
                            com.codeja.master_acdc.ordering.domain.event.OrderCheckoutProgressed
                                progressed
                        && progressed.step()
                            == com.codeja.master_acdc.ordering.domain.checkout.CheckoutStep
                                .STOCK_RESERVED),
            eq(2));
  }

  @Test
  @DisplayName("Respuesta duplicada no repite efectos")
  void should_ignore_duplicate_when_no_progress_or_commands_are_new() {
    CheckoutSaga saga = reserved();
    when(store.load(SAGA)).thenReturn(Optional.of(new StoredCheckoutSaga(saga, 2, CREATED)));

    service.handle(new CheckoutReply.StockReserved(SAGA));

    verify(store, never())
        .save(org.mockito.ArgumentMatchers.any(), org.mockito.ArgumentMatchers.anyInt());
    verifyNoInteractions(processor);
    verifyNoInteractions(checkoutEvents);
    verifyNoInteractions(metrics);
  }

  @Test
  @DisplayName("Cobro tardío reitera anulación sin confirmar")
  void should_enqueue_refund_when_late_payment_is_captured() {
    CheckoutSaga saga = failedAfterRelease(CheckoutFailureReason.PAYMENT_DECLINED);
    CheckoutState before = saga.state();
    when(store.load(SAGA)).thenReturn(Optional.of(new StoredCheckoutSaga(saga, 5, CREATED)));

    service.handle(new CheckoutReply.PaymentCaptured(SAGA));

    assertThat(saga.state()).isEqualTo(before);
    verify(store).save(same(saga), eq(5));
    verify(processor)
        .apply(same(saga), eq(List.of(new CheckoutCommand.RefundPayment(SAGA, ORDER))), eq(NOW));
    verifyNoInteractions(metrics);
  }

  @Test
  @DisplayName("Captura aceptada cuenta antes de completar la compra")
  void should_count_paid_when_capture_advances_before_the_invoice() {
    CheckoutSaga saga = reserved();
    when(store.load(SAGA)).thenReturn(Optional.of(new StoredCheckoutSaga(saga, 2, CREATED)));

    service.handle(new CheckoutReply.PaymentCaptured(SAGA));

    verify(metrics).paid(PaymentMethod.CARD);
    verify(metrics, never()).checkoutFinished(any(), any());
  }

  @ParameterizedTest(name = "{0}")
  @MethodSource("repeatedCaptures")
  @DisplayName("Captura duplicada o tardía no vuelve a contar")
  void should_not_count_paid_when_capture_is_duplicated_or_late(String name, CheckoutSaga saga) {
    CheckoutState before = saga.state();
    when(store.load(SAGA)).thenReturn(Optional.of(new StoredCheckoutSaga(saga, 4, CREATED)));

    service.handle(new CheckoutReply.PaymentCaptured(SAGA));

    assertThat(saga.state()).isEqualTo(before);
    verify(metrics, never()).paid(any());
    verify(metrics, never()).checkoutFinished(any(), any());
    verify(processor, never()).apply(any(), argThat(this::changesOrderOrStock), any());
  }

  @ParameterizedTest(name = "{0}")
  @EnumSource(
      value = CheckoutFailureReason.class,
      names = {
        "PAYMENT_DECLINED",
        "PAYMENT_TIMEOUT",
        "PAYMENT_GATEWAY_UNAVAILABLE",
        "PAYMENT_CAPACITY_EXCEEDED"
      })
  @DisplayName("Fallo de pago cuenta tras terminar la compensación")
  void should_count_rejected_when_failed_by_a_payment_reason(CheckoutFailureReason reason) {
    CheckoutSaga saga = releasable(reason);
    when(store.load(SAGA)).thenReturn(Optional.of(new StoredCheckoutSaga(saga, 3, CREATED)));

    service.handle(new CheckoutReply.StockReleased(SAGA));

    assertThat(saga.state()).isEqualTo(CheckoutState.FAILED);
    assertThat(saga.reason()).contains(reason);
    verify(metrics).paymentRejected(PaymentMethod.CARD, reason);
    verify(metrics).checkoutFinished(PaymentMethod.CARD, Duration.ofSeconds(90));
    verify(metrics, never()).paid(any());
  }

  @ParameterizedTest(name = "{0}")
  @EnumSource(
      value = CheckoutFailureReason.class,
      names = {"INSUFFICIENT_STOCK", "UNKNOWN_PRODUCT", "INVENTORY_TIMEOUT"})
  @DisplayName("Inventario y compensación incompleta no cuentan como rechazo de pago")
  void should_not_count_rejected_when_failure_is_not_a_payment_reason(
      CheckoutFailureReason reason) {
    CheckoutSaga saga = placed();
    when(store.load(SAGA)).thenReturn(Optional.of(new StoredCheckoutSaga(saga, 1, CREATED)));

    service.handle(new CheckoutReply.StockRejected(SAGA, reason));

    verify(metrics, never()).paymentRejected(any(), any());
    verify(metrics).checkoutFinished(PaymentMethod.CARD, Duration.ofSeconds(90));
  }

  @Test
  @DisplayName("Duración sobrevive a la reconstrucción de la SAGA")
  void should_measure_duration_when_completed_from_persisted_creation() {
    CheckoutSaga saga = issuing();
    when(store.load(SAGA)).thenReturn(Optional.of(new StoredCheckoutSaga(saga, 4, CREATED)));

    service.handle(new CheckoutReply.InvoiceIssued(SAGA));

    assertThat(saga.state()).isEqualTo(CheckoutState.COMPLETED);
    verify(metrics).checkoutFinished(PaymentMethod.CARD, Duration.ofSeconds(90));
    verify(metrics, never()).paid(any());
  }

  @Test
  @DisplayName("Estados no terminales y duplicados no añaden duración")
  void should_not_measure_duration_when_state_is_intermediate_or_duplicated() {
    CheckoutSaga intermediate = reserved();
    when(store.load(SAGA))
        .thenReturn(Optional.of(new StoredCheckoutSaga(intermediate, 1, CREATED)));
    service.handle(new CheckoutReply.StockReserved(SAGA));

    CheckoutSaga finished = issuing();
    finished.on(new CheckoutReply.InvoiceIssued(SAGA), NOW);
    when(store.load(SAGA)).thenReturn(Optional.of(new StoredCheckoutSaga(finished, 2, CREATED)));
    service.handle(new CheckoutReply.InvoiceIssued(SAGA));

    verify(metrics, never()).checkoutFinished(any(), any());
  }

  @Test
  @DisplayName("Respuesta sin SAGA se conserva como anomalía")
  void should_reject_when_saga_is_missing() {
    when(store.load(SAGA)).thenReturn(Optional.empty());

    assertThatThrownBy(() -> service.handle(new CheckoutReply.StockReserved(SAGA)))
        .isInstanceOf(CheckoutSagaNotFoundException.class);

    verify(store, never())
        .save(org.mockito.ArgumentMatchers.any(), org.mockito.ArgumentMatchers.anyInt());
    verifyNoInteractions(processor);
  }

  private static Stream<Arguments> repeatedCaptures() {
    return Stream.of(
        Arguments.of("duplicada mientras espera la factura", issuing()),
        Arguments.of("tardía mientras se reembolsa por timeout", refunding()),
        Arguments.of("tardía mientras se libera el stock", releasing()));
  }

  /** Solo la anulación del cobro puede salir de una captura repetida: nada toca pedido ni stock. */
  private boolean changesOrderOrStock(List<CheckoutCommand> commands) {
    return commands.stream()
        .anyMatch(command -> !(command instanceof CheckoutCommand.RefundPayment));
  }

  private static Stream<Arguments> replies() {
    return Stream.concat(earlyReplies(), compensationReplies());
  }

  private static Stream<Arguments> earlyReplies() {
    return Stream.of(
        Arguments.of(
            "reserva aceptada",
            placed(),
            new CheckoutReply.StockReserved(SAGA),
            CheckoutState.CAPTURING_PAYMENT,
            List.of(new CheckoutCommand.CapturePayment(SAGA, ORDER, new BigDecimal("25.30"), EUR))),
        Arguments.of(
            "reserva rechazada",
            placed(),
            new CheckoutReply.StockRejected(SAGA, CheckoutFailureReason.INSUFFICIENT_STOCK),
            CheckoutState.FAILED,
            List.of(
                new CheckoutCommand.RejectOrder(
                    SAGA, ORDER, CheckoutFailureReason.INSUFFICIENT_STOCK))),
        Arguments.of(
            "cobro aceptado",
            reserved(),
            new CheckoutReply.PaymentCaptured(SAGA),
            CheckoutState.ISSUING_INVOICE,
            List.of(
                new CheckoutCommand.ConfirmOrder(SAGA, ORDER),
                new CheckoutCommand.IssueInvoice(SAGA, ORDER, new BigDecimal("25.30"), EUR))),
        Arguments.of(
            "factura emitida",
            issuing(),
            new CheckoutReply.InvoiceIssued(SAGA),
            CheckoutState.COMPLETED,
            List.of()));
  }

  private static Stream<Arguments> compensationReplies() {
    return Stream.of(
        Arguments.of(
            "cobro rechazado",
            reserved(),
            new CheckoutReply.PaymentDeclined(SAGA),
            CheckoutState.RELEASING_STOCK,
            List.of(new CheckoutCommand.ReleaseStock(SAGA, ORDER))),
        Arguments.of(
            "pago no cobrado por pasarela no disponible",
            reserved(),
            new CheckoutReply.PaymentUnavailable(
                SAGA, CheckoutFailureReason.PAYMENT_GATEWAY_UNAVAILABLE),
            CheckoutState.RELEASING_STOCK,
            List.of(new CheckoutCommand.ReleaseStock(SAGA, ORDER))),
        Arguments.of(
            "anulación confirmada",
            refunding(),
            new CheckoutReply.PaymentRefunded(SAGA),
            CheckoutState.RELEASING_STOCK,
            List.of(new CheckoutCommand.ReleaseStock(SAGA, ORDER))),
        Arguments.of(
            "liberación confirmada",
            releasing(),
            new CheckoutReply.StockReleased(SAGA),
            CheckoutState.FAILED,
            List.of(
                new CheckoutCommand.RejectOrder(
                    SAGA, ORDER, CheckoutFailureReason.PAYMENT_DECLINED))));
  }

  private static CheckoutSaga placed() {
    CheckoutSaga saga =
        CheckoutSaga.place(
            new CheckoutData(
                SAGA, ORDER, List.of(new OrderLine(PRODUCT, 2)), new BigDecimal("25.30"), EUR),
            POLICY,
            NOW);
    saga.pullCommands();
    return saga;
  }

  private static CheckoutSaga reserved() {
    CheckoutSaga saga = placed();
    saga.on(new CheckoutReply.StockReserved(SAGA), NOW);
    saga.pullCommands();
    return saga;
  }

  private static CheckoutSaga issuing() {
    CheckoutSaga saga = reserved();
    saga.on(new CheckoutReply.PaymentCaptured(SAGA), NOW);
    saga.pullCommands();
    saga.pullEvents();
    return saga;
  }

  private static CheckoutSaga refunding() {
    CheckoutSaga saga = reserved();
    saga.on(new CheckoutTimeout(SAGA), NOW.plusSeconds(31));
    saga.pullCommands();
    return saga;
  }

  private static CheckoutSaga releasing() {
    CheckoutSaga saga = reserved();
    saga.on(new CheckoutReply.PaymentDeclined(SAGA), NOW);
    saga.pullCommands();
    return saga;
  }

  private static CheckoutSaga releasable(CheckoutFailureReason reason) {
    CheckoutSaga saga =
        switch (reason) {
          case PAYMENT_TIMEOUT -> {
            CheckoutSaga refunding = refunding();
            refunding.on(new CheckoutReply.PaymentRefunded(SAGA), NOW);
            yield refunding;
          }
          case PAYMENT_DECLINED -> releasing();
          case PAYMENT_GATEWAY_UNAVAILABLE, PAYMENT_CAPACITY_EXCEEDED -> {
            CheckoutSaga reserved = reserved();
            reserved.on(new CheckoutReply.PaymentUnavailable(SAGA, reason), NOW);
            yield reserved;
          }
          case INSUFFICIENT_STOCK, UNKNOWN_PRODUCT, INVENTORY_TIMEOUT ->
              throw new IllegalArgumentException("not a payment reason: " + reason);
        };
    saga.pullCommands();
    return saga;
  }

  private static CheckoutSaga failedAfterRelease(CheckoutFailureReason reason) {
    CheckoutSaga saga = reason == CheckoutFailureReason.PAYMENT_TIMEOUT ? refunding() : releasing();
    if (reason == CheckoutFailureReason.PAYMENT_TIMEOUT) {
      saga.on(new CheckoutReply.PaymentRefunded(SAGA), NOW);
    }
    saga.on(new CheckoutReply.StockReleased(SAGA), NOW);
    saga.pullCommands();
    return saga;
  }
}
