package com.codeja.master_acdc.ordering.application;

import static com.codeja.master_acdc.ordering.OrderFixtures.NOW;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.same;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import com.codeja.master_acdc.ordering.domain.checkout.CheckoutCommand;
import com.codeja.master_acdc.ordering.domain.checkout.CheckoutData;
import com.codeja.master_acdc.ordering.domain.checkout.CheckoutFailure;
import com.codeja.master_acdc.ordering.domain.checkout.CheckoutFailureReason;
import com.codeja.master_acdc.ordering.domain.checkout.CheckoutPolicy;
import com.codeja.master_acdc.ordering.domain.checkout.CheckoutProgress;
import com.codeja.master_acdc.ordering.domain.checkout.CheckoutReply;
import com.codeja.master_acdc.ordering.domain.checkout.CheckoutSaga;
import com.codeja.master_acdc.ordering.domain.checkout.CheckoutSnapshot;
import com.codeja.master_acdc.ordering.domain.checkout.CheckoutState;
import com.codeja.master_acdc.ordering.domain.checkout.CompensationStep;
import com.codeja.master_acdc.ordering.domain.checkout.StoredCheckoutSaga;
import com.codeja.master_acdc.ordering.domain.model.OrderLine;
import com.codeja.master_acdc.ordering.domain.port.CheckoutSagaStore;
import com.codeja.master_acdc.ordering.domain.port.PublishCheckoutEvents;
import java.math.BigDecimal;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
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
import org.mockito.InOrder;

class HandleCheckoutTimeoutServiceTest {
  private static final UUID SAGA = UUID.fromString("11111111-1111-1111-1111-111111111111");
  private static final UUID ORDER = UUID.fromString("22222222-2222-2222-2222-222222222222");
  private static final UUID PRODUCT = UUID.fromString("33333333-3333-3333-3333-333333333333");
  private static final Currency EUR = Currency.getInstance("EUR");
  private static final Duration RESERVATION_TIMEOUT = Duration.ofSeconds(10);
  private static final Duration PAYMENT_TIMEOUT = Duration.ofSeconds(30);
  private static final Duration REFUND_TIMEOUT = Duration.ofSeconds(30);
  private static final Duration RELEASE_TIMEOUT = Duration.ofSeconds(10);
  private static final CheckoutPolicy POLICY =
      new CheckoutPolicy(
          RESERVATION_TIMEOUT,
          PAYMENT_TIMEOUT,
          REFUND_TIMEOUT,
          RELEASE_TIMEOUT,
          Duration.ofSeconds(30));
  private static final CheckoutPolicy CUSTOM_POLICY =
      new CheckoutPolicy(
          Duration.ofSeconds(3),
          Duration.ofSeconds(7),
          Duration.ofSeconds(11),
          Duration.ofSeconds(13),
          Duration.ofSeconds(30));

  private final CheckoutSagaStore store = mock(CheckoutSagaStore.class);
  private final CheckoutCommandProcessor processor = mock(CheckoutCommandProcessor.class);
  private final PublishCheckoutEvents checkoutEvents = mock(PublishCheckoutEvents.class);

  @Test
  @DisplayName("Búsqueda acotada y estable de vencidas")
  void should_read_bounded_batch_at_clock_instant_when_finding_overdue() {
    when(store.findOverdue(NOW, HandleCheckoutTimeoutService.BATCH_SIZE)).thenReturn(List.of(SAGA));

    assertThat(serviceAt(NOW).findOverdue()).containsExactly(SAGA);
  }

  @Test
  @DisplayName("Timeout de inventario")
  void should_start_release_when_reservation_deadline_is_reached() {
    CheckoutSaga saga = placed(POLICY);
    Instant at = NOW.plus(RESERVATION_TIMEOUT);
    given(saga, 7, at);

    serviceAt(at).handle(SAGA);

    assertThat(saga.state()).isEqualTo(CheckoutState.RELEASING_STOCK);
    assertThat(saga.deadline()).contains(at.plus(RELEASE_TIMEOUT));
    assertThat(saga.reason()).contains(CheckoutFailureReason.INVENTORY_TIMEOUT);
    assertThat(saga.retries()).isZero();
    verify(store).save(same(saga), eq(7));
    verify(processor)
        .apply(same(saga), eq(List.of(new CheckoutCommand.ReleaseStock(SAGA, ORDER))), eq(at));
  }

  @Test
  @DisplayName("Timeout de pagos")
  void should_start_refund_when_payment_deadline_is_exceeded() {
    CheckoutSaga saga = reserved(POLICY);
    Instant at = NOW.plus(PAYMENT_TIMEOUT).plusNanos(1);
    given(saga, 4, at);

    serviceAt(at).handle(SAGA);

    assertThat(saga.state()).isEqualTo(CheckoutState.REFUNDING_PAYMENT);
    assertThat(saga.deadline()).contains(at.plus(REFUND_TIMEOUT));
    assertThat(saga.reason()).contains(CheckoutFailureReason.PAYMENT_TIMEOUT);
    verify(processor)
        .apply(same(saga), eq(List.of(new CheckoutCommand.RefundPayment(SAGA, ORDER))), eq(at));
  }

  @Test
  @DisplayName("Cadencia independiente conserva la política de cada compra")
  void should_keep_persisted_policy_when_creation_defaults_change() {
    CheckoutSaga saga = placed(CUSTOM_POLICY);
    Instant at = NOW.plus(CUSTOM_POLICY.reservationTimeout());
    given(saga, 2, at);

    serviceAt(at).handle(SAGA);

    assertThat(saga.policy()).isEqualTo(CUSTOM_POLICY);
    assertThat(saga.deadline()).contains(at.plus(CUSTOM_POLICY.releaseTimeout()));
    assertThat(saga.deadline()).isNotEqualTo(Optional.of(at.plus(RELEASE_TIMEOUT)));
  }

  @Test
  @DisplayName("Candidata ausente no tiene efectos")
  void should_ignore_candidate_when_claim_is_empty() {
    when(store.loadOverdue(SAGA, NOW)).thenReturn(Optional.empty());

    serviceAt(NOW).handle(SAGA);

    verify(store, never()).save(any(), anyInt());
    verifyNoInteractions(processor);
  }

  @Test
  @DisplayName("Candidata anticipada no tiene efectos")
  void should_ignore_claim_when_deadline_has_not_arrived() {
    CheckoutSaga saga = placed(POLICY);
    given(saga, 1, NOW);
    CheckoutSnapshot before = saga.snapshot();

    serviceAt(NOW).handle(SAGA);

    assertThat(saga.snapshot()).isEqualTo(before);
    verify(store, never()).save(any(), anyInt());
    verifyNoInteractions(processor);
  }

  @ParameterizedTest
  @EnumSource(
      value = CheckoutState.class,
      names = {"COMPLETED", "FAILED", "COMPENSATION_STUCK"})
  @DisplayName("Estados sin plazo no tienen efectos")
  void should_ignore_claim_when_state_has_no_deadline(CheckoutState state) {
    CheckoutSaga saga = terminal(state);
    Instant at = NOW.plus(Duration.ofDays(1));
    given(saga, 3, at);

    serviceAt(at).handle(SAGA);

    assertThat(saga.state()).isEqualTo(state);
    verify(store, never()).save(any(), anyInt());
    verifyNoInteractions(processor);
  }

  @ParameterizedTest(name = "{0}")
  @MethodSource("compensations")
  @DisplayName("Compensación sin respuesta reintenta con presupuesto nuevo")
  void should_retry_compensation_when_its_deadline_is_reached(
      String name, CheckoutSaga saga, Instant deadline, CheckoutCommand command) {
    given(saga, 5, deadline);

    serviceAt(deadline).handle(SAGA);

    assertThat(saga.retries()).isEqualTo(2);
    assertThat(saga.deadline()).contains(deadline.plus(policyTimeoutFor(saga)));
    verify(processor).apply(same(saga), eq(List.of(command)), eq(deadline));
  }

  @ParameterizedTest(name = "{0}")
  @MethodSource("exhaustedCompensations")
  @DisplayName("Compensación sin respuesta agota reintentos")
  void should_get_stuck_when_compensation_deadline_expires_after_three_retries(
      String name, CheckoutSaga saga, Instant deadline, CheckoutCommand alert) {
    given(saga, 5, deadline);

    serviceAt(deadline).handle(SAGA);

    assertThat(saga.state()).isEqualTo(CheckoutState.COMPENSATION_STUCK);
    assertThat(saga.deadline()).isEmpty();
    assertThat(saga.retries()).isEqualTo(3);
    verify(processor).apply(same(saga), eq(List.of(alert)), eq(deadline));
  }

  @Test
  @DisplayName("CAS antes del procesador")
  void should_confirm_version_before_processing_when_timeout_advances() {
    CheckoutSaga saga = placed(POLICY);
    Instant at = NOW.plus(RESERVATION_TIMEOUT);
    given(saga, 9, at);

    serviceAt(at).handle(SAGA);

    InOrder order = inOrder(store, processor);
    order.verify(store).save(same(saga), eq(9));
    order.verify(processor).apply(same(saga), any(), eq(at));
  }

  @Test
  void should_propagate_store_failure_when_save_fails_without_retry() {
    CheckoutSaga saga = placed(POLICY);
    Instant at = NOW.plus(RESERVATION_TIMEOUT);
    given(saga, 9, at);
    when(store.save(any(), anyInt())).thenThrow(new IllegalStateException("save failed"));

    assertThatThrownBy(() -> serviceAt(at).handle(SAGA)).isInstanceOf(IllegalStateException.class);

    verify(store).save(same(saga), eq(9));
    verifyNoInteractions(processor);
    verifyNoInteractions(checkoutEvents);
  }

  @Test
  void should_propagate_processor_failure_when_apply_fails_without_retry() {
    CheckoutSaga saga = placed(POLICY);
    Instant at = NOW.plus(RESERVATION_TIMEOUT);
    given(saga, 9, at);
    org.mockito.Mockito.doThrow(new IllegalStateException("apply failed"))
        .when(processor)
        .apply(any(), any(), any());

    assertThatThrownBy(() -> serviceAt(at).handle(SAGA)).isInstanceOf(IllegalStateException.class);

    verify(store).save(same(saga), eq(9));
    verify(processor).apply(any(), any(), eq(at));
  }

  @Test
  @DisplayName("Vencimiento elegible publica su paso con la versión confirmada")
  void should_publish_timeout_steps_when_deadline_expires() {
    CheckoutSaga saga = placed(POLICY);
    saga.pullEvents();
    Instant at = NOW.plus(RESERVATION_TIMEOUT);
    given(saga, 9, at);
    when(store.save(any(), anyInt())).thenReturn(10);

    serviceAt(at).handle(SAGA);

    verify(checkoutEvents)
        .publish(
            org.mockito.ArgumentMatchers.argThat(
                events ->
                    events.size() == 2
                        && events.getFirst()
                            instanceof
                            com.codeja.master_acdc.ordering.domain.event.OrderCheckoutProgressed
                                first
                        && first.step()
                            == com.codeja.master_acdc.ordering.domain.checkout.CheckoutStep
                                .INVENTORY_TIMEOUT),
            eq(10));
  }

  private HandleCheckoutTimeoutService serviceAt(Instant instant) {
    return new HandleCheckoutTimeoutService(
        store, processor, checkoutEvents, Clock.fixed(instant, ZoneOffset.UTC));
  }

  private void given(CheckoutSaga saga, int version, Instant at) {
    when(store.loadOverdue(SAGA, at))
        .thenReturn(Optional.of(new StoredCheckoutSaga(saga, version, NOW)));
  }

  private static Stream<Arguments> compensations() {
    return Stream.of(
        Arguments.of(
            "anulación",
            refunding(POLICY, 1),
            NOW.plus(PAYMENT_TIMEOUT),
            new CheckoutCommand.RefundPayment(SAGA, ORDER)),
        Arguments.of(
            "liberación",
            releasing(POLICY, 1),
            NOW.plus(RELEASE_TIMEOUT),
            new CheckoutCommand.ReleaseStock(SAGA, ORDER)));
  }

  private static Stream<Arguments> exhaustedCompensations() {
    return Stream.of(
        Arguments.of(
            "anulación",
            refunding(POLICY, 3),
            NOW.plus(PAYMENT_TIMEOUT),
            new CheckoutCommand.AlertCompensationStuck(SAGA, CompensationStep.REFUND_PAYMENT)),
        Arguments.of(
            "liberación",
            releasing(POLICY, 3),
            NOW.plus(RELEASE_TIMEOUT),
            new CheckoutCommand.AlertCompensationStuck(SAGA, CompensationStep.RELEASE_STOCK)));
  }

  private static Duration policyTimeoutFor(CheckoutSaga saga) {
    return saga.state() == CheckoutState.REFUNDING_PAYMENT ? REFUND_TIMEOUT : RELEASE_TIMEOUT;
  }

  private static CheckoutData data() {
    return new CheckoutData(
        SAGA, ORDER, List.of(new OrderLine(PRODUCT, 2)), new BigDecimal("25.30"), EUR);
  }

  private static CheckoutSaga placed(CheckoutPolicy policy) {
    CheckoutSaga saga = CheckoutSaga.place(data(), policy, NOW);
    saga.pullCommands();
    return saga;
  }

  private static CheckoutSaga reserved(CheckoutPolicy policy) {
    CheckoutSaga saga = placed(policy);
    saga.on(new CheckoutReply.StockReserved(SAGA), NOW);
    saga.pullCommands();
    return saga;
  }

  private static CheckoutSaga refunding(CheckoutPolicy policy, int retries) {
    return CheckoutSaga.restore(
        new CheckoutSnapshot(
            data(),
            policy,
            new CheckoutProgress(
                CheckoutState.REFUNDING_PAYMENT,
                Optional.of(NOW.plus(policy.paymentTimeout())),
                retries,
                CheckoutFailure.compensating(
                    CheckoutFailureReason.PAYMENT_TIMEOUT, CompensationStep.REFUND_PAYMENT),
                true)));
  }

  private static CheckoutSaga releasing(CheckoutPolicy policy, int retries) {
    return CheckoutSaga.restore(
        new CheckoutSnapshot(
            data(),
            policy,
            new CheckoutProgress(
                CheckoutState.RELEASING_STOCK,
                Optional.of(NOW.plus(policy.releaseTimeout())),
                retries,
                CheckoutFailure.compensating(
                    CheckoutFailureReason.INVENTORY_TIMEOUT, CompensationStep.RELEASE_STOCK),
                false)));
  }

  private static CheckoutSaga terminal(CheckoutState state) {
    CheckoutProgress progress =
        switch (state) {
          case COMPLETED ->
              new CheckoutProgress(
                  CheckoutState.COMPLETED, Optional.empty(), 0, CheckoutFailure.none(), true);
          case FAILED ->
              new CheckoutProgress(
                  CheckoutState.FAILED,
                  Optional.empty(),
                  0,
                  CheckoutFailure.failed(CheckoutFailureReason.PAYMENT_DECLINED),
                  true);
          case COMPENSATION_STUCK ->
              new CheckoutProgress(
                  CheckoutState.COMPENSATION_STUCK,
                  Optional.empty(),
                  3,
                  CheckoutFailure.compensating(
                      CheckoutFailureReason.PAYMENT_TIMEOUT, CompensationStep.REFUND_PAYMENT),
                  true);
          default -> throw new IllegalArgumentException("not a terminal state: " + state);
        };
    return CheckoutSaga.restore(new CheckoutSnapshot(data(), POLICY, progress));
  }
}
