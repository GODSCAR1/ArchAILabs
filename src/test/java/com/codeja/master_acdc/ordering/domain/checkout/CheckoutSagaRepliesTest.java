package com.codeja.master_acdc.ordering.domain.checkout;

import static com.codeja.master_acdc.ordering.domain.checkout.CheckoutSagaFixture.LINES;
import static com.codeja.master_acdc.ordering.domain.checkout.CheckoutSagaFixture.NOW;
import static com.codeja.master_acdc.ordering.domain.checkout.CheckoutSagaFixture.ORDER_ID;
import static com.codeja.master_acdc.ordering.domain.checkout.CheckoutSagaFixture.PAYMENT_TIMEOUT;
import static com.codeja.master_acdc.ordering.domain.checkout.CheckoutSagaFixture.SAGA_ID;
import static com.codeja.master_acdc.ordering.domain.checkout.CheckoutSagaFixture.failed;
import static com.codeja.master_acdc.ordering.domain.checkout.CheckoutSagaFixture.inState;
import static com.codeja.master_acdc.ordering.domain.checkout.CheckoutSagaFixture.placed;
import static com.codeja.master_acdc.ordering.domain.checkout.CheckoutSagaFixture.refunding;
import static com.codeja.master_acdc.ordering.domain.checkout.CheckoutSagaFixture.releasing;
import static com.codeja.master_acdc.ordering.domain.checkout.CheckoutSagaFixture.stuck;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.codeja.master_acdc.ordering.domain.checkout.CheckoutReply.PaymentCaptured;
import com.codeja.master_acdc.ordering.domain.checkout.CheckoutReply.PaymentDeclined;
import com.codeja.master_acdc.ordering.domain.checkout.CheckoutReply.PaymentRefunded;
import com.codeja.master_acdc.ordering.domain.checkout.CheckoutReply.PaymentUnavailable;
import com.codeja.master_acdc.ordering.domain.checkout.CheckoutReply.StockReserved;
import com.codeja.master_acdc.ordering.domain.checkout.CheckoutSagaFixture.Entry;
import com.codeja.master_acdc.ordering.domain.event.OrderCheckoutProgressed;
import com.codeja.master_acdc.ordering.domain.exception.CheckoutCorrelationException;
import java.util.stream.Stream;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.EnumSource;
import org.junit.jupiter.params.provider.MethodSource;

class CheckoutSagaRepliesTest {

  @Test
  @DisplayName("Cobro tardío mientras se anula")
  void should_ignore_late_capture_when_refunding() {
    CheckoutSaga saga = refunding(0);
    CheckoutSnapshot before = saga.snapshot();

    saga.on(new PaymentCaptured(SAGA_ID), NOW.plusSeconds(31));

    assertThat(saga.snapshot()).isEqualTo(before);
    assertThat(saga.pullCommands()).isEmpty();
  }

  @Test
  @DisplayName("Cobro tardío mientras se libera tras pedir cobro")
  void should_reiterate_refund_when_late_capture_arrives_and_releasing() {
    CheckoutSaga saga = releasing(CheckoutFailureReason.PAYMENT_TIMEOUT, true, 1);
    CheckoutSnapshot before = saga.snapshot();

    saga.on(new PaymentCaptured(SAGA_ID), NOW.plusSeconds(31));

    assertThat(saga.snapshot()).isEqualTo(before);
    assertThat(saga.pullCommands())
        .containsExactly(new CheckoutCommand.RefundPayment(SAGA_ID, ORDER_ID));
  }

  @Test
  @DisplayName("Cobro tardío tras fallo que pidió cobro")
  void should_reiterate_refund_when_late_capture_arrives_and_failed() {
    CheckoutSaga saga = failed(CheckoutFailureReason.PAYMENT_DECLINED, true);
    CheckoutSnapshot before = saga.snapshot();

    saga.on(new PaymentCaptured(SAGA_ID), NOW.plusSeconds(31));

    assertThat(saga.snapshot()).isEqualTo(before);
    assertThat(saga.pullCommands())
        .containsExactly(new CheckoutCommand.RefundPayment(SAGA_ID, ORDER_ID));
  }

  @ParameterizedTest
  @EnumSource(
      value = CompensationStep.class,
      names = {"REFUND_PAYMENT", "RELEASE_STOCK"})
  @DisplayName("Cobro tardío con compensación atascada tras pedir cobro")
  void should_reiterate_refund_when_late_capture_arrives_and_stuck(CompensationStep step) {
    CheckoutSaga saga = stuck(step, true);
    CheckoutSnapshot before = saga.snapshot();

    saga.on(new PaymentCaptured(SAGA_ID), NOW.plusSeconds(31));

    assertThat(saga.snapshot()).isEqualTo(before);
    assertThat(saga.pullCommands())
        .containsExactly(new CheckoutCommand.RefundPayment(SAGA_ID, ORDER_ID));
  }

  @Test
  @DisplayName("Cobro no solicitado durante la reserva")
  void should_ignore_capture_when_payment_was_never_requested_and_reserving() {
    CheckoutSaga saga = placed();
    CheckoutSnapshot before = saga.snapshot();

    saga.on(new PaymentCaptured(SAGA_ID), NOW.plusSeconds(1));

    assertThat(saga.snapshot()).isEqualTo(before);
    assertThat(saga.pullCommands())
        .containsExactly(new CheckoutCommand.ReserveStock(SAGA_ID, ORDER_ID, LINES));
  }

  @Test
  @DisplayName("Cobro no solicitado mientras se libera")
  void should_ignore_capture_when_payment_was_never_requested_and_releasing() {
    CheckoutSaga saga = releasing(CheckoutFailureReason.INVENTORY_TIMEOUT, false, 0);
    CheckoutSnapshot before = saga.snapshot();

    saga.on(new PaymentCaptured(SAGA_ID), NOW.plusSeconds(1));

    assertThat(saga.snapshot()).isEqualTo(before);
    assertThat(saga.pullCommands()).isEmpty();
  }

  @Test
  @DisplayName("Cobro no solicitado tras fallo de inventario")
  void should_ignore_capture_when_payment_was_never_requested_and_failed() {
    CheckoutSaga saga = failed(CheckoutFailureReason.INVENTORY_TIMEOUT, false);
    CheckoutSnapshot before = saga.snapshot();

    saga.on(new PaymentCaptured(SAGA_ID), NOW.plusSeconds(1));

    assertThat(saga.snapshot()).isEqualTo(before);
    assertThat(saga.pullCommands()).isEmpty();
  }

  @Test
  @DisplayName("Cobro no solicitado con liberación atascada")
  void should_ignore_capture_when_payment_was_never_requested_and_stuck() {
    CheckoutSaga saga = stuck(CompensationStep.RELEASE_STOCK, false);
    CheckoutSnapshot before = saga.snapshot();

    saga.on(new PaymentCaptured(SAGA_ID), NOW.plusSeconds(1));

    assertThat(saga.snapshot()).isEqualTo(before);
    assertThat(saga.pullCommands()).isEmpty();
  }

  @Test
  @DisplayName("Cobro duplicado tras compra completada")
  void should_ignore_duplicate_capture_when_completed() {
    CheckoutSaga saga = inState(CheckoutState.COMPLETED);
    CheckoutSnapshot before = saga.snapshot();

    saga.on(new PaymentCaptured(SAGA_ID), NOW.plusSeconds(1));

    assertThat(saga.snapshot()).isEqualTo(before);
    assertThat(saga.pullCommands()).isEmpty();
  }

  @ParameterizedTest
  @EnumSource(
      value = Entry.class,
      names = {"PAYMENT_DECLINED", "PAYMENT_REFUNDED", "STOCK_RELEASED", "RETRY"})
  @DisplayName("Respuesta fuera de estado durante la reserva")
  void should_ignore_out_of_state_entry_when_reserving(Entry entry) {
    CheckoutSaga saga = placed();
    CheckoutSnapshot before = saga.snapshot();

    entry.apply(saga, NOW.plusSeconds(1));

    assertThat(saga.snapshot()).isEqualTo(before);
    assertThat(saga.pullCommands())
        .containsExactly(new CheckoutCommand.ReserveStock(SAGA_ID, ORDER_ID, LINES));
  }

  @ParameterizedTest
  @EnumSource(
      value = Entry.class,
      names = {"STOCK_RESERVED", "STOCK_REJECTED", "PAYMENT_REFUNDED", "STOCK_RELEASED", "RETRY"})
  @DisplayName("Reserva duplicada o tardía durante el cobro")
  void should_ignore_out_of_state_entry_when_capturing(Entry entry) {
    CheckoutSaga saga = drivenCapturing();
    CheckoutSnapshot before = saga.snapshot();

    entry.apply(saga, NOW.plusSeconds(1));

    assertThat(saga.snapshot()).isEqualTo(before);
    assertThat(saga.pullCommands())
        .containsExactly(
            new CheckoutCommand.CapturePayment(
                SAGA_ID, ORDER_ID, CheckoutSagaFixture.TOTAL, CheckoutSagaFixture.EUR));
  }

  @ParameterizedTest
  @EnumSource(
      value = Entry.class,
      names = {"STOCK_RESERVED", "STOCK_REJECTED", "PAYMENT_DECLINED", "STOCK_RELEASED", "RETRY"})
  @DisplayName("Respuesta fuera de estado durante la anulación")
  void should_ignore_out_of_state_entry_when_refunding(Entry entry) {
    CheckoutSaga saga = drivenRefunding();
    CheckoutSnapshot before = saga.snapshot();

    entry.apply(saga, NOW.plusSeconds(1));

    assertThat(saga.snapshot()).isEqualTo(before);
    assertThat(saga.pullCommands())
        .containsExactly(new CheckoutCommand.RefundPayment(SAGA_ID, ORDER_ID));
  }

  @ParameterizedTest
  @EnumSource(
      value = Entry.class,
      names = {"STOCK_RESERVED", "STOCK_REJECTED", "PAYMENT_DECLINED", "PAYMENT_REFUNDED", "RETRY"})
  @DisplayName("Respuesta fuera de estado durante la liberación")
  void should_ignore_out_of_state_entry_when_releasing(Entry entry) {
    CheckoutSaga saga = drivenReleasing();
    CheckoutSnapshot before = saga.snapshot();

    entry.apply(saga, NOW.plusSeconds(1));

    assertThat(saga.snapshot()).isEqualTo(before);
    assertThat(saga.pullCommands())
        .containsExactly(new CheckoutCommand.ReleaseStock(SAGA_ID, ORDER_ID));
  }

  @ParameterizedTest
  @MethodSource("foreignStuckEntries")
  @DisplayName("Respuesta ajena al paso atascado")
  void should_ignore_entry_when_it_does_not_belong_to_stuck_step(
      CompensationStep step, Entry entry) {
    CheckoutSaga saga = stuck(step, step == CompensationStep.REFUND_PAYMENT);
    CheckoutSnapshot before = saga.snapshot();

    entry.apply(saga, NOW.plusSeconds(1));

    assertThat(saga.snapshot()).isEqualTo(before);
    assertThat(saga.pullCommands()).isEmpty();
  }

  static Stream<Arguments> foreignStuckEntries() {
    return Stream.of(
        Arguments.of(CompensationStep.REFUND_PAYMENT, Entry.STOCK_RESERVED),
        Arguments.of(CompensationStep.REFUND_PAYMENT, Entry.STOCK_REJECTED),
        Arguments.of(CompensationStep.REFUND_PAYMENT, Entry.PAYMENT_DECLINED),
        Arguments.of(CompensationStep.REFUND_PAYMENT, Entry.STOCK_RELEASED),
        Arguments.of(CompensationStep.RELEASE_STOCK, Entry.STOCK_RESERVED),
        Arguments.of(CompensationStep.RELEASE_STOCK, Entry.STOCK_REJECTED),
        Arguments.of(CompensationStep.RELEASE_STOCK, Entry.PAYMENT_DECLINED),
        Arguments.of(CompensationStep.RELEASE_STOCK, Entry.PAYMENT_REFUNDED));
  }

  @ParameterizedTest
  @EnumSource(
      value = Entry.class,
      names = {
        "STOCK_RESERVED",
        "STOCK_REJECTED",
        "PAYMENT_DECLINED",
        "PAYMENT_REFUNDED",
        "STOCK_RELEASED",
        "TIMEOUT",
        "RETRY"
      })
  @DisplayName("Respuesta o timeout tras compra completada")
  void should_ignore_entry_when_completed(Entry entry) {
    CheckoutSaga saga = inState(CheckoutState.COMPLETED);
    CheckoutSnapshot before = saga.snapshot();

    entry.apply(saga, NOW.plusSeconds(1));

    assertThat(saga.snapshot()).isEqualTo(before);
    assertThat(saga.pullCommands()).isEmpty();
  }

  @ParameterizedTest
  @EnumSource(
      value = Entry.class,
      names = {
        "STOCK_RESERVED",
        "STOCK_REJECTED",
        "PAYMENT_DECLINED",
        "PAYMENT_REFUNDED",
        "STOCK_RELEASED",
        "TIMEOUT",
        "RETRY"
      })
  @DisplayName("Respuesta o timeout tras compra fallida")
  void should_ignore_entry_when_failed(Entry entry) {
    CheckoutSaga saga = inState(CheckoutState.FAILED);
    CheckoutSnapshot before = saga.snapshot();

    entry.apply(saga, NOW.plusSeconds(1));

    assertThat(saga.snapshot()).isEqualTo(before);
    assertThat(saga.pullCommands()).isEmpty();
  }

  @ParameterizedTest
  @EnumSource(
      value = CompensationStep.class,
      names = {"REFUND_PAYMENT", "RELEASE_STOCK"})
  @DisplayName("Timeout de compensación atascada no relanza")
  void should_ignore_timeout_when_stuck(CompensationStep step) {
    CheckoutSaga saga = stuck(step, step == CompensationStep.REFUND_PAYMENT);
    CheckoutSnapshot before = saga.snapshot();

    saga.on(new CheckoutTimeout(SAGA_ID), NOW.plusSeconds(3_600));

    assertThat(saga.snapshot()).isEqualTo(before);
    assertThat(saga.pullCommands()).isEmpty();
  }

  @Test
  @DisplayName("Pasarela no disponible libera stock sin devolución")
  void should_release_stock_without_refund_when_payment_is_unavailable() {
    CheckoutSaga saga = drivenCapturing();
    saga.pullCommands();

    saga.on(
        new PaymentUnavailable(SAGA_ID, CheckoutFailureReason.PAYMENT_GATEWAY_UNAVAILABLE),
        NOW.plusSeconds(1));

    assertThat(saga.state()).isEqualTo(CheckoutState.RELEASING_STOCK);
    assertThat(saga.reason()).contains(CheckoutFailureReason.PAYMENT_GATEWAY_UNAVAILABLE);
    assertThat(saga.pullCommands())
        .containsExactly(new CheckoutCommand.ReleaseStock(SAGA_ID, ORDER_ID));
    assertThat(saga.pullEvents())
        .last()
        .isInstanceOfSatisfying(
            OrderCheckoutProgressed.class,
            event -> assertThat(event.step()).isEqualTo(CheckoutStep.RELEASE_STARTED));
  }

  @Test
  @DisplayName("Indisponibilidad de otra saga no cambia el coordinador")
  void should_reject_unavailable_when_saga_differs() {
    CheckoutSaga saga = drivenCapturing();
    saga.pullCommands();
    saga.pullEvents();
    CheckoutSnapshot before = saga.snapshot();

    assertThatThrownBy(
            () ->
                saga.on(
                    new PaymentUnavailable(
                        CheckoutSagaFixture.OTHER_SAGA_ID,
                        CheckoutFailureReason.PAYMENT_GATEWAY_UNAVAILABLE),
                    NOW.plusSeconds(1)))
        .isInstanceOf(CheckoutCorrelationException.class);

    assertThat(saga.snapshot()).isEqualTo(before);
    assertThat(saga.pullCommands()).isEmpty();
  }

  @Test
  @DisplayName("Capacidad excedida libera stock sin devolución")
  void should_release_stock_without_refund_when_capacity_is_exceeded() {
    CheckoutSaga saga = drivenCapturing();
    saga.pullCommands();

    saga.on(
        new PaymentUnavailable(SAGA_ID, CheckoutFailureReason.PAYMENT_CAPACITY_EXCEEDED),
        NOW.plusSeconds(1));

    assertThat(saga.state()).isEqualTo(CheckoutState.RELEASING_STOCK);
    assertThat(saga.reason()).contains(CheckoutFailureReason.PAYMENT_CAPACITY_EXCEEDED);
    assertThat(saga.pullCommands())
        .containsExactly(new CheckoutCommand.ReleaseStock(SAGA_ID, ORDER_ID));
  }

  @Test
  @DisplayName("Indisponibilidad no se confunde con rechazo por tarjeta")
  void should_keep_unavailable_reason_when_card_is_declined() {
    CheckoutSaga unavailable = drivenCapturing();
    unavailable.on(
        new PaymentUnavailable(SAGA_ID, CheckoutFailureReason.PAYMENT_CAPACITY_EXCEEDED),
        NOW.plusSeconds(1));
    CheckoutSaga declined = drivenCapturing();
    declined.on(new PaymentDeclined(SAGA_ID), NOW.plusSeconds(1));

    assertThat(unavailable.reason()).contains(CheckoutFailureReason.PAYMENT_CAPACITY_EXCEEDED);
    assertThat(declined.reason()).contains(CheckoutFailureReason.PAYMENT_DECLINED);
  }

  @Test
  @DisplayName("Indisponibilidad tardía tras el timeout se ignora")
  void should_ignore_unavailable_when_refunding() {
    CheckoutSaga saga = refunding(0);
    CheckoutSnapshot before = saga.snapshot();

    saga.on(
        new PaymentUnavailable(SAGA_ID, CheckoutFailureReason.PAYMENT_GATEWAY_UNAVAILABLE),
        NOW.plusSeconds(31));

    assertThat(saga.snapshot()).isEqualTo(before);
    assertThat(saga.pullCommands()).isEmpty();
  }

  private static CheckoutSaga drivenCapturing() {
    CheckoutSaga saga = placed();
    saga.pullCommands();
    saga.on(new StockReserved(SAGA_ID), NOW);
    return saga;
  }

  private static CheckoutSaga drivenRefunding() {
    CheckoutSaga saga = drivenCapturing();
    saga.pullCommands();
    saga.on(new CheckoutTimeout(SAGA_ID), NOW.plus(PAYMENT_TIMEOUT));
    return saga;
  }

  private static CheckoutSaga drivenReleasing() {
    CheckoutSaga saga = drivenRefunding();
    saga.pullCommands();
    saga.on(new PaymentRefunded(SAGA_ID), NOW.plusSeconds(31));
    return saga;
  }
}
