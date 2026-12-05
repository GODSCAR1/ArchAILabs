package com.codeja.master_acdc.ordering.domain.checkout;

import static com.codeja.master_acdc.ordering.domain.checkout.CheckoutSagaFixture.DATA;
import static com.codeja.master_acdc.ordering.domain.checkout.CheckoutSagaFixture.EUR;
import static com.codeja.master_acdc.ordering.domain.checkout.CheckoutSagaFixture.LINES;
import static com.codeja.master_acdc.ordering.domain.checkout.CheckoutSagaFixture.NOW;
import static com.codeja.master_acdc.ordering.domain.checkout.CheckoutSagaFixture.ORDER_ID;
import static com.codeja.master_acdc.ordering.domain.checkout.CheckoutSagaFixture.PAYMENT_TIMEOUT;
import static com.codeja.master_acdc.ordering.domain.checkout.CheckoutSagaFixture.POLICY;
import static com.codeja.master_acdc.ordering.domain.checkout.CheckoutSagaFixture.PRODUCT_A;
import static com.codeja.master_acdc.ordering.domain.checkout.CheckoutSagaFixture.REFUND_TIMEOUT;
import static com.codeja.master_acdc.ordering.domain.checkout.CheckoutSagaFixture.RELEASE_TIMEOUT;
import static com.codeja.master_acdc.ordering.domain.checkout.CheckoutSagaFixture.RESERVATION_TIMEOUT;
import static com.codeja.master_acdc.ordering.domain.checkout.CheckoutSagaFixture.SAGA_ID;
import static com.codeja.master_acdc.ordering.domain.checkout.CheckoutSagaFixture.TOTAL;
import static com.codeja.master_acdc.ordering.domain.checkout.CheckoutSagaFixture.failed;
import static com.codeja.master_acdc.ordering.domain.checkout.CheckoutSagaFixture.inState;
import static com.codeja.master_acdc.ordering.domain.checkout.CheckoutSagaFixture.placed;
import static com.codeja.master_acdc.ordering.domain.checkout.CheckoutSagaFixture.progress;
import static com.codeja.master_acdc.ordering.domain.checkout.CheckoutSagaFixture.releasing;
import static com.codeja.master_acdc.ordering.domain.checkout.CheckoutSagaFixture.snapshotFor;
import static com.codeja.master_acdc.ordering.domain.checkout.CheckoutSagaFixture.stuck;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.codeja.master_acdc.ordering.domain.checkout.CheckoutReply.PaymentCaptured;
import com.codeja.master_acdc.ordering.domain.checkout.CheckoutSagaFixture.Entry;
import com.codeja.master_acdc.ordering.domain.exception.CheckoutCorrelationException;
import com.codeja.master_acdc.ordering.domain.exception.InvalidCheckoutException;
import com.codeja.master_acdc.ordering.domain.model.OrderLine;
import java.math.BigDecimal;
import java.time.Duration;
import java.util.Arrays;
import java.util.List;
import java.util.Optional;
import java.util.function.Supplier;
import java.util.stream.Stream;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.function.Executable;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;

class CheckoutSagaSnapshotTest {

  @ParameterizedTest
  @MethodSource("everyStateAndEntry")
  @DisplayName("Identificador de otra SAGA se rechaza")
  void should_reject_entry_when_saga_id_differs(CheckoutSaga saga, Entry entry) {
    CheckoutSnapshot before = saga.snapshot();

    assertThatThrownBy(() -> entry.applyWrongSaga(saga, NOW))
        .isInstanceOf(CheckoutCorrelationException.class);
    assertThat(saga.snapshot()).isEqualTo(before);
    assertThat(saga.pullCommands()).isEmpty();
  }

  @Test
  @DisplayName("Identificador de otra SAGA se rechaza")
  void should_keep_pending_commands_when_saga_id_differs() {
    CheckoutSaga saga = placed();

    assertThatThrownBy(() -> Entry.PAYMENT_DECLINED.applyWrongSaga(saga, NOW))
        .isInstanceOf(CheckoutCorrelationException.class);
    assertThat(saga.pullCommands())
        .containsExactly(new CheckoutCommand.ReserveStock(SAGA_ID, ORDER_ID, LINES));
  }

  @ParameterizedTest
  @MethodSource("invalidStarts")
  @DisplayName("Datos iniciales inválidos se rechazan")
  void should_reject_invalid_data_when_placing(Executable start) {
    assertThatThrownBy(start::execute).isInstanceOf(InvalidCheckoutException.class);
  }

  @Test
  @DisplayName("Datos iniciales inválidos se rechazan")
  void should_accept_zero_total_and_minimal_positive_timeouts_when_valid() {
    CheckoutData data = new CheckoutData(SAGA_ID, ORDER_ID, LINES, BigDecimal.ZERO, EUR);
    CheckoutPolicy policy =
        new CheckoutPolicy(
            Duration.ofNanos(1), Duration.ofNanos(1), Duration.ofNanos(1), Duration.ofNanos(1));

    CheckoutSaga saga = CheckoutSaga.place(data, policy, NOW);

    assertThat(saga.total()).isZero();
    assertThat(saga.deadline()).contains(NOW.plusNanos(1));
  }

  @ParameterizedTest
  @MethodSource("incoherentProgresses")
  @DisplayName("Estado reconstruido incoherente se rechaza")
  void should_reject_incoherent_snapshot_when_restoring(CheckoutProgress progress) {
    CheckoutSnapshot snapshot = new CheckoutSnapshot(DATA, POLICY, progress);

    assertThatThrownBy(() -> CheckoutSaga.restore(snapshot))
        .isInstanceOf(InvalidCheckoutException.class);
  }

  @Test
  @DisplayName("Estado reconstruido incoherente se rechaza")
  void should_reject_missing_snapshot_parts_when_restoring() {
    assertThatThrownBy(() -> CheckoutSaga.restore(null))
        .isInstanceOf(InvalidCheckoutException.class);
    assertThatThrownBy(
            () -> CheckoutSaga.restore(new CheckoutSnapshot(null, POLICY, coherentProgress())))
        .isInstanceOf(InvalidCheckoutException.class);
    assertThatThrownBy(
            () -> CheckoutSaga.restore(new CheckoutSnapshot(DATA, null, coherentProgress())))
        .isInstanceOf(InvalidCheckoutException.class);
    assertThatThrownBy(() -> CheckoutSaga.restore(new CheckoutSnapshot(DATA, POLICY, null)))
        .isInstanceOf(InvalidCheckoutException.class);
  }

  @Test
  @DisplayName("Extraer comandos vacía la cola")
  void should_empty_queue_when_commands_are_pulled() {
    CheckoutSaga saga = placed();

    List<CheckoutCommand> commands = saga.pullCommands();

    assertThat(commands)
        .containsExactly(new CheckoutCommand.ReserveStock(SAGA_ID, ORDER_ID, LINES));
    assertThatThrownBy(commands::clear).isInstanceOf(UnsupportedOperationException.class);
    assertThat(saga.pullCommands()).isEmpty();
  }

  @Test
  @DisplayName("Reinicio del orquestador desde estado")
  void should_continue_without_commands_when_restored() {
    CheckoutSaga saga = inState(CheckoutState.CAPTURING_PAYMENT);

    assertThat(saga.pullCommands()).isEmpty();

    saga.on(new PaymentCaptured(SAGA_ID), NOW.plusSeconds(2));

    assertThat(saga.state()).isEqualTo(CheckoutState.COMPLETED);
    assertThat(saga.pullCommands())
        .containsExactly(new CheckoutCommand.ConfirmOrder(SAGA_ID, ORDER_ID));
  }

  @ParameterizedTest
  @MethodSource("validSnapshots")
  @DisplayName("Reconstrucción de todos los estados conserva decisiones")
  void should_preserve_decisions_when_restored(CheckoutSnapshot snapshot) {
    CheckoutSaga restored = CheckoutSaga.restore(snapshot);

    assertThat(restored.snapshot()).isEqualTo(snapshot);
    assertThat(restored.state()).isEqualTo(snapshot.progress().state());
    assertThat(restored.deadline()).isEqualTo(snapshot.progress().deadline());
    assertThat(restored.retries()).isEqualTo(snapshot.progress().retries());
    assertThat(restored.reason()).isEqualTo(snapshot.progress().failure().reason());
    assertThat(restored.compensationStep()).isEqualTo(snapshot.progress().failure().step());
    assertThat(restored.paymentRequested()).isEqualTo(snapshot.progress().paymentRequested());
    assertThat(restored.pullCommands()).isEmpty();
  }

  static Stream<Arguments> everyStateAndEntry() {
    List<Supplier<CheckoutSaga>> states =
        List.of(
            () -> inState(CheckoutState.RESERVING_STOCK),
            () -> inState(CheckoutState.CAPTURING_PAYMENT),
            () -> inState(CheckoutState.COMPLETED),
            () -> inState(CheckoutState.REFUNDING_PAYMENT),
            () -> inState(CheckoutState.RELEASING_STOCK),
            () -> inState(CheckoutState.COMPENSATION_STUCK),
            () -> inState(CheckoutState.FAILED),
            () -> stuck(CompensationStep.REFUND_PAYMENT, true),
            () -> stuck(CompensationStep.RELEASE_STOCK, false),
            () -> releasing(CheckoutFailureReason.PAYMENT_TIMEOUT, true, 1),
            () -> failed(CheckoutFailureReason.PAYMENT_DECLINED, true));
    return states.stream()
        .flatMap(state -> Stream.of(Entry.values()).map(entry -> Arguments.of(state.get(), entry)));
  }

  static Stream<Executable> invalidStarts() {
    return Stream.of(
        () -> CheckoutSaga.place(null, POLICY, NOW),
        () -> CheckoutSaga.place(DATA, null, NOW),
        () -> CheckoutSaga.place(DATA, POLICY, null),
        () -> new CheckoutData(null, ORDER_ID, LINES, TOTAL, EUR),
        () -> new CheckoutData(SAGA_ID, null, LINES, TOTAL, EUR),
        () -> new CheckoutData(SAGA_ID, ORDER_ID, null, TOTAL, EUR),
        () -> new CheckoutData(SAGA_ID, ORDER_ID, List.of(), TOTAL, EUR),
        () ->
            new CheckoutData(
                SAGA_ID,
                ORDER_ID,
                List.of(new OrderLine(PRODUCT_A, 1), new OrderLine(PRODUCT_A, 2)),
                TOTAL,
                EUR),
        () ->
            new CheckoutData(
                SAGA_ID, ORDER_ID, Arrays.asList(new OrderLine(PRODUCT_A, 1), null), TOTAL, EUR),
        () -> new CheckoutData(SAGA_ID, ORDER_ID, LINES, null, EUR),
        () -> new CheckoutData(SAGA_ID, ORDER_ID, LINES, new BigDecimal("-0.01"), EUR),
        () -> new CheckoutData(SAGA_ID, ORDER_ID, LINES, TOTAL, null),
        () -> new CheckoutPolicy(null, PAYMENT_TIMEOUT, REFUND_TIMEOUT, RELEASE_TIMEOUT),
        () -> new CheckoutPolicy(Duration.ZERO, PAYMENT_TIMEOUT, REFUND_TIMEOUT, RELEASE_TIMEOUT),
        () ->
            new CheckoutPolicy(
                RESERVATION_TIMEOUT, Duration.ofSeconds(-1), REFUND_TIMEOUT, RELEASE_TIMEOUT),
        () -> new CheckoutPolicy(RESERVATION_TIMEOUT, PAYMENT_TIMEOUT, null, RELEASE_TIMEOUT),
        () ->
            new CheckoutPolicy(
                RESERVATION_TIMEOUT, PAYMENT_TIMEOUT, REFUND_TIMEOUT, Duration.ofSeconds(-1)));
  }

  static Stream<CheckoutProgress> incoherentProgresses() {
    return Stream.of(
            reservingIncoherences(),
            capturingIncoherences(),
            refundingIncoherences(),
            releasingIncoherences(),
            stuckIncoherences(),
            completedIncoherences(),
            failedIncoherences())
        .flatMap(stream -> stream);
  }

  private static Stream<CheckoutProgress> reservingIncoherences() {
    return Stream.of(
        progress(CheckoutState.RESERVING_STOCK, NOW.plus(RESERVATION_TIMEOUT), -1, none(), false),
        progress(CheckoutState.RESERVING_STOCK, NOW.plus(RESERVATION_TIMEOUT), 4, none(), false),
        progress(CheckoutState.RESERVING_STOCK, null, 0, none(), false),
        progress(CheckoutState.RESERVING_STOCK, NOW.plus(RESERVATION_TIMEOUT), 0, none(), true),
        progress(CheckoutState.RESERVING_STOCK, NOW.plus(RESERVATION_TIMEOUT), 1, none(), false),
        progress(
            CheckoutState.RESERVING_STOCK,
            NOW.plus(RESERVATION_TIMEOUT),
            0,
            stepOnly(CompensationStep.RELEASE_STOCK),
            false),
        progress(
            CheckoutState.RESERVING_STOCK,
            NOW.plus(RESERVATION_TIMEOUT),
            0,
            CheckoutFailure.failed(CheckoutFailureReason.INSUFFICIENT_STOCK),
            false));
  }

  private static Stream<CheckoutProgress> capturingIncoherences() {
    return Stream.of(
        progress(CheckoutState.CAPTURING_PAYMENT, NOW.plus(PAYMENT_TIMEOUT), 0, none(), false),
        progress(CheckoutState.CAPTURING_PAYMENT, null, 0, none(), true),
        progress(CheckoutState.CAPTURING_PAYMENT, NOW.plus(PAYMENT_TIMEOUT), 1, none(), true),
        progress(
            CheckoutState.CAPTURING_PAYMENT,
            NOW.plus(PAYMENT_TIMEOUT),
            0,
            stepOnly(CompensationStep.REFUND_PAYMENT),
            true),
        progress(
            CheckoutState.CAPTURING_PAYMENT,
            NOW.plus(PAYMENT_TIMEOUT),
            0,
            CheckoutFailure.failed(CheckoutFailureReason.PAYMENT_DECLINED),
            true));
  }

  private static Stream<CheckoutProgress> refundingIncoherences() {
    return Stream.of(
        progress(
            CheckoutState.REFUNDING_PAYMENT,
            NOW.plus(REFUND_TIMEOUT),
            0,
            CheckoutFailure.compensating(
                CheckoutFailureReason.PAYMENT_TIMEOUT, CompensationStep.REFUND_PAYMENT),
            false),
        progress(
            CheckoutState.REFUNDING_PAYMENT,
            null,
            0,
            CheckoutFailure.compensating(
                CheckoutFailureReason.PAYMENT_TIMEOUT, CompensationStep.REFUND_PAYMENT),
            true),
        progress(
            CheckoutState.REFUNDING_PAYMENT,
            NOW.plus(REFUND_TIMEOUT),
            0,
            CheckoutFailure.compensating(
                CheckoutFailureReason.PAYMENT_DECLINED, CompensationStep.REFUND_PAYMENT),
            true),
        progress(
            CheckoutState.REFUNDING_PAYMENT,
            NOW.plus(REFUND_TIMEOUT),
            0,
            CheckoutFailure.compensating(
                CheckoutFailureReason.PAYMENT_TIMEOUT, CompensationStep.RELEASE_STOCK),
            true));
  }

  private static Stream<CheckoutProgress> releasingIncoherences() {
    return Stream.of(
        progress(CheckoutState.RELEASING_STOCK, NOW.plus(RELEASE_TIMEOUT), 0, none(), false),
        progress(
            CheckoutState.RELEASING_STOCK,
            NOW.plus(RELEASE_TIMEOUT),
            -1,
            CheckoutFailure.compensating(
                CheckoutFailureReason.INVENTORY_TIMEOUT, CompensationStep.RELEASE_STOCK),
            false),
        progress(
            CheckoutState.RELEASING_STOCK,
            NOW.plus(RELEASE_TIMEOUT),
            4,
            CheckoutFailure.compensating(
                CheckoutFailureReason.INVENTORY_TIMEOUT, CompensationStep.RELEASE_STOCK),
            false),
        progress(
            CheckoutState.RELEASING_STOCK,
            NOW.plus(RELEASE_TIMEOUT),
            0,
            stepOnly(CompensationStep.RELEASE_STOCK),
            false),
        progress(
            CheckoutState.RELEASING_STOCK,
            null,
            0,
            CheckoutFailure.compensating(
                CheckoutFailureReason.INVENTORY_TIMEOUT, CompensationStep.RELEASE_STOCK),
            false),
        progress(
            CheckoutState.RELEASING_STOCK,
            NOW.plus(RELEASE_TIMEOUT),
            0,
            CheckoutFailure.compensating(
                CheckoutFailureReason.INVENTORY_TIMEOUT, CompensationStep.REFUND_PAYMENT),
            false));
  }

  private static Stream<CheckoutProgress> stuckIncoherences() {
    return Stream.of(
        progress(CheckoutState.COMPENSATION_STUCK, null, 3, none(), false),
        progress(
            CheckoutState.COMPENSATION_STUCK,
            null,
            3,
            stepOnly(CompensationStep.RELEASE_STOCK),
            false),
        progress(
            CheckoutState.COMPENSATION_STUCK,
            null,
            3,
            CheckoutFailure.failed(CheckoutFailureReason.INVENTORY_TIMEOUT),
            false),
        progress(
            CheckoutState.COMPENSATION_STUCK,
            NOW.plus(RELEASE_TIMEOUT),
            3,
            CheckoutFailure.compensating(
                CheckoutFailureReason.INVENTORY_TIMEOUT, CompensationStep.RELEASE_STOCK),
            false),
        progress(
            CheckoutState.COMPENSATION_STUCK,
            null,
            2,
            CheckoutFailure.compensating(
                CheckoutFailureReason.PAYMENT_TIMEOUT, CompensationStep.REFUND_PAYMENT),
            true),
        progress(
            CheckoutState.COMPENSATION_STUCK,
            null,
            3,
            CheckoutFailure.compensating(
                CheckoutFailureReason.PAYMENT_TIMEOUT, CompensationStep.REFUND_PAYMENT),
            false));
  }

  private static Stream<CheckoutProgress> completedIncoherences() {
    return Stream.of(
        progress(CheckoutState.COMPLETED, null, 0, none(), false),
        progress(CheckoutState.COMPLETED, NOW.plus(RELEASE_TIMEOUT), 0, none(), true),
        progress(CheckoutState.COMPLETED, null, 0, stepOnly(CompensationStep.RELEASE_STOCK), true),
        progress(
            CheckoutState.COMPLETED,
            null,
            0,
            CheckoutFailure.failed(CheckoutFailureReason.INSUFFICIENT_STOCK),
            true),
        progress(CheckoutState.COMPLETED, null, 1, none(), true));
  }

  private static Stream<CheckoutProgress> failedIncoherences() {
    return Stream.of(
        progress(CheckoutState.FAILED, null, 0, none(), true),
        progress(
            CheckoutState.FAILED,
            NOW.plus(RELEASE_TIMEOUT),
            0,
            CheckoutFailure.failed(CheckoutFailureReason.PAYMENT_DECLINED),
            true),
        progress(
            CheckoutState.FAILED,
            null,
            0,
            CheckoutFailure.compensating(
                CheckoutFailureReason.INVENTORY_TIMEOUT, CompensationStep.RELEASE_STOCK),
            false),
        progress(
            CheckoutState.FAILED,
            null,
            1,
            CheckoutFailure.failed(CheckoutFailureReason.INSUFFICIENT_STOCK),
            false));
  }

  static Stream<CheckoutSnapshot> validSnapshots() {
    return Stream.concat(
        Stream.of(
            snapshotFor(CheckoutState.RESERVING_STOCK),
            snapshotFor(CheckoutState.CAPTURING_PAYMENT),
            snapshotFor(CheckoutState.COMPLETED),
            snapshotFor(CheckoutState.REFUNDING_PAYMENT),
            snapshotFor(CheckoutState.RELEASING_STOCK),
            snapshotFor(CheckoutState.COMPENSATION_STUCK),
            snapshotFor(CheckoutState.FAILED)),
        Stream.of(
            stuckRefundSnapshot(),
            paymentDeclinedReleasingSnapshot(),
            unknownProductFailedSnapshot(),
            paymentTimeoutFailedSnapshot()));
  }

  private static CheckoutSnapshot stuckRefundSnapshot() {
    return new CheckoutSnapshot(
        DATA,
        POLICY,
        progress(
            CheckoutState.COMPENSATION_STUCK,
            null,
            3,
            CheckoutFailure.compensating(
                CheckoutFailureReason.PAYMENT_TIMEOUT, CompensationStep.REFUND_PAYMENT),
            true));
  }

  private static CheckoutSnapshot paymentDeclinedReleasingSnapshot() {
    return new CheckoutSnapshot(
        DATA,
        POLICY,
        progress(
            CheckoutState.RELEASING_STOCK,
            NOW.plus(RELEASE_TIMEOUT),
            3,
            CheckoutFailure.compensating(
                CheckoutFailureReason.PAYMENT_DECLINED, CompensationStep.RELEASE_STOCK),
            true));
  }

  private static CheckoutSnapshot unknownProductFailedSnapshot() {
    return new CheckoutSnapshot(
        DATA,
        POLICY,
        progress(
            CheckoutState.FAILED,
            null,
            0,
            CheckoutFailure.failed(CheckoutFailureReason.UNKNOWN_PRODUCT),
            false));
  }

  private static CheckoutSnapshot paymentTimeoutFailedSnapshot() {
    return new CheckoutSnapshot(
        DATA,
        POLICY,
        progress(
            CheckoutState.FAILED,
            null,
            0,
            CheckoutFailure.failed(CheckoutFailureReason.PAYMENT_TIMEOUT),
            true));
  }

  private static CheckoutFailure none() {
    return CheckoutFailure.none();
  }

  private static CheckoutFailure stepOnly(CompensationStep step) {
    return new CheckoutFailure(Optional.empty(), Optional.of(step));
  }

  private static CheckoutProgress coherentProgress() {
    return progress(CheckoutState.RESERVING_STOCK, NOW.plus(RESERVATION_TIMEOUT), 0, none(), false);
  }
}
