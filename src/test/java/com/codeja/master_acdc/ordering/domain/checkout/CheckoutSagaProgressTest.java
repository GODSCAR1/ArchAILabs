package com.codeja.master_acdc.ordering.domain.checkout;

import static com.codeja.master_acdc.ordering.domain.checkout.CheckoutSagaFixture.LINES;
import static com.codeja.master_acdc.ordering.domain.checkout.CheckoutSagaFixture.NOW;
import static com.codeja.master_acdc.ordering.domain.checkout.CheckoutSagaFixture.ORDER_ID;
import static com.codeja.master_acdc.ordering.domain.checkout.CheckoutSagaFixture.SAGA_ID;
import static com.codeja.master_acdc.ordering.domain.checkout.CheckoutSagaFixture.failed;
import static com.codeja.master_acdc.ordering.domain.checkout.CheckoutSagaFixture.inState;
import static com.codeja.master_acdc.ordering.domain.checkout.CheckoutSagaFixture.placed;
import static com.codeja.master_acdc.ordering.domain.checkout.CheckoutSagaFixture.refunding;
import static com.codeja.master_acdc.ordering.domain.checkout.CheckoutSagaFixture.releasing;
import static com.codeja.master_acdc.ordering.domain.checkout.CheckoutSagaFixture.stuck;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.codeja.master_acdc.ordering.domain.checkout.CheckoutSagaFixture.Entry;
import com.codeja.master_acdc.ordering.domain.event.OrderCheckoutProgressed;
import com.codeja.master_acdc.ordering.domain.exception.CheckoutCorrelationException;
import java.time.Instant;
import java.util.List;
import java.util.stream.Stream;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.EnumSource;
import org.junit.jupiter.params.provider.MethodSource;

class CheckoutSagaProgressTest {
  @Test
  @DisplayName("Inicio y recuperación se distinguen de su confirmación")
  void should_record_initial_progress_when_checkout_is_placed() {
    CheckoutSaga saga = placed();

    assertEvents(saga, List.of(CheckoutStep.CHECKOUT_STARTED), NOW);
    assertThat(saga.pullCommands())
        .containsExactly(new CheckoutCommand.ReserveStock(SAGA_ID, ORDER_ID, LINES));
  }

  @ParameterizedTest
  @MethodSource("acceptedTransitions")
  @DisplayName("Inicio y recuperación se distinguen de su confirmación")
  void should_record_post_decision_progress_when_transition_is_accepted(Transition transition) {
    Instant at = NOW.plusSeconds(120);

    transition.entry().apply(transition.saga(), at);

    assertThat(transition.saga().state()).isEqualTo(transition.state());
    assertEvents(transition.saga(), transition.steps(), at);
    transition.saga().pullCommands();
    transition.entry().apply(transition.saga(), at);
    assertThat(transition.saga().pullEvents()).isEmpty();
    assertThat(transition.saga().pullCommands()).isEmpty();
  }

  @Test
  @DisplayName("Duplicados y no ops no añaden progreso")
  void should_keep_events_immutable_and_independent_when_queues_are_drained() {
    CheckoutSaga saga = placed();
    var initial = saga.pullEvents();
    assertThatThrownBy(initial::clear).isInstanceOf(UnsupportedOperationException.class);
    assertThat(saga.pullEvents()).isEmpty();

    saga.on(new CheckoutReply.StockReserved(SAGA_ID), NOW.plusSeconds(1));

    assertThat(initial).hasSize(1);
    assertThat(initial.getFirst())
        .isInstanceOfSatisfying(
            OrderCheckoutProgressed.class,
            event -> assertThat(event.progress().state()).isEqualTo(CheckoutState.RESERVING_STOCK));
    assertEvents(saga, List.of(CheckoutStep.STOCK_RESERVED), NOW.plusSeconds(1));
    assertThat(saga.pullCommands()).hasSize(2);
  }

  @ParameterizedTest
  @EnumSource(CheckoutState.class)
  @DisplayName("Duplicados y no ops no añaden progreso")
  void should_restore_without_events_when_snapshot_is_valid(CheckoutState state) {
    CheckoutSaga saga = inState(state);

    assertThat(saga.state()).isEqualTo(state);
    assertThat(saga.pullEvents()).isEmpty();
    assertThat(saga.pullCommands()).isEmpty();
  }

  @ParameterizedTest
  @MethodSource("ignoredEntries")
  @DisplayName("Duplicados y no ops no añaden progreso")
  void should_keep_progress_and_events_when_entry_is_ignored(CheckoutSaga saga, Entry entry) {
    CheckoutSnapshot before = saga.snapshot();

    entry.apply(saga, NOW);

    assertThat(saga.snapshot()).isEqualTo(before);
    assertThat(saga.pullEvents()).isEmpty();
    assertThat(saga.pullCommands()).isEmpty();
  }

  @ParameterizedTest
  @EnumSource(Entry.class)
  @DisplayName("Identificador de otra SAGA se rechaza")
  void should_keep_pending_event_when_correlation_is_invalid(Entry entry) {
    CheckoutSaga saga = placed();
    CheckoutSnapshot before = saga.snapshot();

    assertThatThrownBy(() -> entry.applyWrongSaga(saga, NOW))
        .isInstanceOf(CheckoutCorrelationException.class);

    assertThat(saga.snapshot()).isEqualTo(before);
    assertEvents(saga, List.of(CheckoutStep.CHECKOUT_STARTED), NOW);
    assertThat(saga.pullCommands())
        .containsExactly(new CheckoutCommand.ReserveStock(SAGA_ID, ORDER_ID, LINES));
  }

  @ParameterizedTest
  @MethodSource("lateCaptures")
  @DisplayName("Cobro tardío conserva la anulación sin avance ficticio")
  void should_reiterate_refund_without_event_when_late_capture_does_not_advance(CheckoutSaga saga) {
    CheckoutSnapshot before = saga.snapshot();

    saga.on(new CheckoutReply.PaymentCaptured(SAGA_ID), NOW.plusSeconds(120));

    assertThat(saga.snapshot()).isEqualTo(before);
    assertThat(saga.pullEvents()).isEmpty();
    assertThat(saga.pullCommands())
        .containsExactly(new CheckoutCommand.RefundPayment(SAGA_ID, ORDER_ID));
  }

  private static void assertEvents(CheckoutSaga saga, List<CheckoutStep> steps, Instant at) {
    var events =
        saga.pullEvents().stream()
            .map(
                event ->
                    switch (event) {
                      case OrderCheckoutProgressed progressed -> progressed;
                    })
            .toList();
    assertThat(events).extracting(OrderCheckoutProgressed::step).containsExactlyElementsOf(steps);
    assertThat(events)
        .allSatisfy(
            event -> {
              assertThat(event.sagaId()).isEqualTo(SAGA_ID);
              assertThat(event.orderId()).isEqualTo(ORDER_ID);
              assertThat(event.occurredAt()).isEqualTo(at);
              assertThat(event.progress()).isEqualTo(saga.snapshot().progress());
            });
    assertThat(saga.pullEvents()).isEmpty();
  }

  static Stream<Transition> acceptedTransitions() {
    return Stream.concat(replyTransitions(), compensationTransitions());
  }

  private static Stream<Transition> replyTransitions() {
    return Stream.of(
        transition(
            inState(CheckoutState.RESERVING_STOCK),
            Entry.STOCK_RESERVED,
            CheckoutState.CAPTURING_PAYMENT,
            CheckoutStep.STOCK_RESERVED),
        transition(
            inState(CheckoutState.RESERVING_STOCK),
            Entry.STOCK_REJECTED,
            CheckoutState.FAILED,
            CheckoutStep.STOCK_REJECTED),
        transition(
            inState(CheckoutState.CAPTURING_PAYMENT),
            Entry.PAYMENT_CAPTURED,
            CheckoutState.ISSUING_INVOICE,
            CheckoutStep.PAYMENT_CAPTURED,
            CheckoutStep.INVOICE_REQUESTED),
        transition(
            inState(CheckoutState.CAPTURING_PAYMENT),
            Entry.PAYMENT_DECLINED,
            CheckoutState.RELEASING_STOCK,
            CheckoutStep.PAYMENT_DECLINED,
            CheckoutStep.RELEASE_STARTED),
        transition(
            inState(CheckoutState.RESERVING_STOCK),
            Entry.TIMEOUT,
            CheckoutState.RELEASING_STOCK,
            CheckoutStep.INVENTORY_TIMEOUT,
            CheckoutStep.RELEASE_STARTED),
        transition(
            inState(CheckoutState.CAPTURING_PAYMENT),
            Entry.TIMEOUT,
            CheckoutState.REFUNDING_PAYMENT,
            CheckoutStep.PAYMENT_TIMEOUT,
            CheckoutStep.REFUND_STARTED));
  }

  private static Stream<Transition> compensationTransitions() {
    return Stream.concat(
        Stream.of(CompensationStep.values()).flatMap(CheckoutSagaProgressTest::recoveryTransitions),
        java.util.stream.IntStream.range(0, 3)
            .boxed()
            .flatMap(
                retries ->
                    Stream.of(
                        transition(
                            refunding(retries),
                            Entry.TIMEOUT,
                            CheckoutState.REFUNDING_PAYMENT,
                            CheckoutStep.COMPENSATION_RETRIED),
                        transition(
                            releasing(CheckoutFailureReason.INVENTORY_TIMEOUT, false, retries),
                            Entry.TIMEOUT,
                            CheckoutState.RELEASING_STOCK,
                            CheckoutStep.COMPENSATION_RETRIED))));
  }

  private static Stream<Transition> recoveryTransitions(CompensationStep step) {
    boolean refund = step == CompensationStep.REFUND_PAYMENT;
    CheckoutState state = refund ? CheckoutState.REFUNDING_PAYMENT : CheckoutState.RELEASING_STOCK;
    CheckoutSaga waiting =
        refund ? refunding(3) : releasing(CheckoutFailureReason.INVENTORY_TIMEOUT, false, 3);
    Entry confirmation = refund ? Entry.PAYMENT_REFUNDED : Entry.STOCK_RELEASED;
    List<CheckoutStep> confirmed =
        refund
            ? List.of(CheckoutStep.PAYMENT_REFUNDED, CheckoutStep.RELEASE_STARTED)
            : List.of(CheckoutStep.STOCK_RELEASED);
    CheckoutState confirmedState = refund ? CheckoutState.RELEASING_STOCK : CheckoutState.FAILED;
    return Stream.of(
        transition(
            waiting,
            Entry.TIMEOUT,
            CheckoutState.COMPENSATION_STUCK,
            CheckoutStep.COMPENSATION_STUCK),
        new Transition(
            refund ? refunding(0) : releasing(CheckoutFailureReason.INVENTORY_TIMEOUT, false, 0),
            confirmation,
            confirmedState,
            confirmed),
        new Transition(stuck(step, refund), confirmation, confirmedState, confirmed),
        transition(
            stuck(step, refund),
            Entry.RETRY,
            state,
            CheckoutStep.COMPENSATION_RELAUNCHED,
            refund ? CheckoutStep.REFUND_STARTED : CheckoutStep.RELEASE_STARTED));
  }

  private static Transition transition(
      CheckoutSaga saga, Entry entry, CheckoutState state, CheckoutStep... steps) {
    return new Transition(saga, entry, state, List.of(steps));
  }

  static Stream<Arguments> ignoredEntries() {
    Stream<Arguments> terminal =
        Stream.of(CheckoutState.COMPLETED, CheckoutState.FAILED)
            .flatMap(
                state ->
                    Stream.of(Entry.values()).map(entry -> Arguments.of(inState(state), entry)));
    Stream<Arguments> other =
        Stream.of(
            Arguments.of(inState(CheckoutState.CAPTURING_PAYMENT), Entry.STOCK_RESERVED),
            Arguments.of(inState(CheckoutState.REFUNDING_PAYMENT), Entry.PAYMENT_CAPTURED),
            Arguments.of(inState(CheckoutState.RELEASING_STOCK), Entry.PAYMENT_REFUNDED),
            Arguments.of(stuck(CompensationStep.REFUND_PAYMENT, true), Entry.STOCK_RELEASED),
            Arguments.of(stuck(CompensationStep.RELEASE_STOCK, false), Entry.PAYMENT_REFUNDED));
    Stream<Arguments> earlyTimeouts =
        Stream.of(
                CheckoutState.RESERVING_STOCK,
                CheckoutState.CAPTURING_PAYMENT,
                CheckoutState.REFUNDING_PAYMENT,
                CheckoutState.RELEASING_STOCK,
                CheckoutState.COMPENSATION_STUCK)
            .map(state -> Arguments.of(inState(state), Entry.TIMEOUT));
    return Stream.concat(terminal, Stream.concat(other, earlyTimeouts));
  }

  static Stream<CheckoutSaga> lateCaptures() {
    return Stream.of(
        releasing(CheckoutFailureReason.PAYMENT_TIMEOUT, true, 1),
        failed(CheckoutFailureReason.PAYMENT_TIMEOUT, true),
        stuck(CompensationStep.REFUND_PAYMENT, true),
        stuck(CompensationStep.RELEASE_STOCK, true));
  }

  private record Transition(
      CheckoutSaga saga, Entry entry, CheckoutState state, List<CheckoutStep> steps) {}
}
