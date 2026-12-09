package com.codeja.master_acdc.ordering.domain.checkout;

import static com.codeja.master_acdc.ordering.domain.checkout.CheckoutSagaFixture.EUR;
import static com.codeja.master_acdc.ordering.domain.checkout.CheckoutSagaFixture.INVOICE_TIMEOUT;
import static com.codeja.master_acdc.ordering.domain.checkout.CheckoutSagaFixture.NOW;
import static com.codeja.master_acdc.ordering.domain.checkout.CheckoutSagaFixture.ORDER_ID;
import static com.codeja.master_acdc.ordering.domain.checkout.CheckoutSagaFixture.OTHER_SAGA_ID;
import static com.codeja.master_acdc.ordering.domain.checkout.CheckoutSagaFixture.SAGA_ID;
import static com.codeja.master_acdc.ordering.domain.checkout.CheckoutSagaFixture.TOTAL;
import static com.codeja.master_acdc.ordering.domain.checkout.CheckoutSagaFixture.inState;
import static com.codeja.master_acdc.ordering.domain.checkout.CheckoutSagaFixture.issuing;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.codeja.master_acdc.ordering.domain.event.OrderCheckoutProgressed;
import com.codeja.master_acdc.ordering.domain.exception.CheckoutCorrelationException;
import java.time.Instant;
import java.util.List;
import java.util.stream.Stream;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.junit.jupiter.params.provider.MethodSource;
import org.junit.jupiter.params.provider.ValueSource;

/**
 * Paso reintentable de factura: transiciones, aviso único, saturación y ausencia de compensación.
 */
class CheckoutSagaInvoiceStepTest {

  @Test
  @DisplayName("Cobro aceptado confirma y solicita factura")
  void should_confirm_and_request_invoice_when_payment_is_captured() {
    CheckoutSaga saga = capturing();

    saga.on(new CheckoutReply.PaymentCaptured(SAGA_ID), NOW.plusSeconds(4));

    assertThat(saga.state()).isEqualTo(CheckoutState.ISSUING_INVOICE);
    assertThat(saga.deadline()).contains(NOW.plusSeconds(4).plus(INVOICE_TIMEOUT));
    assertThat(saga.retries()).isZero();
    assertThat(saga.paymentRequested()).isTrue();
    assertThat(saga.reason()).isEmpty();
    assertThat(saga.compensationStep()).isEmpty();
    assertThat(saga.pullCommands())
        .containsExactly(
            new CheckoutCommand.ConfirmOrder(SAGA_ID, ORDER_ID),
            new CheckoutCommand.IssueInvoice(SAGA_ID, ORDER_ID, TOTAL, EUR));
    assertThat(steps(saga))
        .containsExactly(CheckoutStep.PAYMENT_CAPTURED, CheckoutStep.INVOICE_REQUESTED);
    assertNoCompensation(saga);
  }

  @Test
  @DisplayName("Cobro aceptado duplicado durante la espera de factura")
  void should_keep_state_when_capture_is_duplicated_while_waiting_invoice() {
    CheckoutSaga saga = issuing(0);
    saga.pullCommands();
    saga.pullEvents();
    CheckoutSnapshot before = saga.snapshot();

    saga.on(new CheckoutReply.PaymentCaptured(SAGA_ID), NOW.plusSeconds(1));

    assertThat(saga.snapshot()).isEqualTo(before);
    assertThat(saga.pullCommands()).isEmpty();
    assertThat(saga.pullEvents()).isEmpty();
  }

  @Test
  @DisplayName("Factura emitida completa la compra")
  void should_complete_purchase_when_invoice_is_issued() {
    CheckoutSaga saga = issuing(2);
    saga.pullCommands();
    saga.pullEvents();

    saga.on(new CheckoutReply.InvoiceIssued(SAGA_ID), NOW.plusSeconds(3));

    assertThat(saga.state()).isEqualTo(CheckoutState.COMPLETED);
    assertThat(saga.deadline()).isEmpty();
    assertThat(saga.retries()).isEqualTo(2);
    assertThat(saga.reason()).isEmpty();
    assertThat(saga.paymentRequested()).isTrue();
    assertThat(saga.pullCommands()).isEmpty();
    assertThat(steps(saga)).containsExactly(CheckoutStep.INVOICE_ISSUED);
  }

  @Test
  @DisplayName("Factura emitida con otra SAGA se rechaza")
  void should_reject_invoice_issued_when_saga_id_differs() {
    CheckoutSaga saga = issuing(0);
    CheckoutSnapshot before = saga.snapshot();

    assertThatThrownBy(
            () -> saga.on(new CheckoutReply.InvoiceIssued(OTHER_SAGA_ID), NOW.plusSeconds(3)))
        .isInstanceOf(CheckoutCorrelationException.class);

    assertThat(saga.snapshot()).isEqualTo(before);
    assertThat(saga.pullCommands()).isEmpty();
    assertThat(saga.pullEvents()).isEmpty();
  }

  @Test
  @DisplayName("Factura emitida duplicada tras completar se ignora")
  void should_keep_completed_when_invoice_is_issued_again() {
    CheckoutSaga saga = completing(1);
    saga.pullCommands();
    saga.pullEvents();
    CheckoutSnapshot before = saga.snapshot();

    saga.on(new CheckoutReply.InvoiceIssued(SAGA_ID), NOW.plusSeconds(10));

    assertThat(saga.snapshot()).isEqualTo(before);
    assertThat(saga.pullCommands()).isEmpty();
    assertThat(saga.pullEvents()).isEmpty();
  }

  @ParameterizedTest
  @EnumSource(
      value = CheckoutState.class,
      names = {
        "RESERVING_STOCK",
        "CAPTURING_PAYMENT",
        "REFUNDING_PAYMENT",
        "RELEASING_STOCK",
        "COMPENSATION_STUCK",
        "FAILED"
      })
  @DisplayName("Factura emitida fuera de la espera no reabre la compra")
  void should_keep_state_when_invoice_is_issued_outside_the_wait(CheckoutState state) {
    CheckoutSaga saga = inState(state);
    saga.pullCommands();
    saga.pullEvents();
    CheckoutSnapshot before = saga.snapshot();

    saga.on(new CheckoutReply.InvoiceIssued(SAGA_ID), NOW.plusSeconds(10));

    assertThat(saga.snapshot()).isEqualTo(before);
    assertThat(saga.pullCommands()).isEmpty();
    assertThat(saga.pullEvents()).isEmpty();
  }

  @ParameterizedTest
  @ValueSource(ints = {0, 1})
  @DisplayName("Primer y segundo vencimiento reintentan sin aviso")
  void should_resend_invoice_without_warning_when_first_or_second_timeout_expires(int retries) {
    CheckoutSaga saga = issuing(retries);
    saga.pullCommands();
    saga.pullEvents();
    Instant deadline = saga.deadline().orElseThrow();

    saga.on(new CheckoutTimeout(SAGA_ID), deadline);

    assertThat(saga.state()).isEqualTo(CheckoutState.ISSUING_INVOICE);
    assertThat(saga.retries()).isEqualTo(retries + 1);
    assertThat(saga.deadline()).contains(deadline.plus(INVOICE_TIMEOUT));
    assertThat(saga.pullCommands())
        .containsExactly(new CheckoutCommand.IssueInvoice(SAGA_ID, ORDER_ID, TOTAL, EUR));
    assertThat(saga.pullEvents()).isEmpty();
    assertNoCompensation(saga);
  }

  @Test
  @DisplayName("Tercer vencimiento registra el aviso una vez")
  void should_warn_once_when_third_timeout_expires() {
    CheckoutSaga saga = issuing(2);
    saga.pullCommands();
    saga.pullEvents();
    Instant deadline = saga.deadline().orElseThrow();

    saga.on(new CheckoutTimeout(SAGA_ID), deadline);

    assertThat(saga.state()).isEqualTo(CheckoutState.ISSUING_INVOICE);
    assertThat(saga.retries()).isEqualTo(3);
    assertThat(saga.deadline()).contains(deadline.plus(INVOICE_TIMEOUT));
    assertThat(saga.pullCommands())
        .containsExactly(
            new CheckoutCommand.IssueInvoice(SAGA_ID, ORDER_ID, TOTAL, EUR),
            new CheckoutCommand.WarnInvoiceRetry(SAGA_ID, ORDER_ID));
    assertThat(steps(saga)).containsExactly(CheckoutStep.INVOICE_RETRY_WARNING);
    assertNoCompensation(saga);
  }

  @ParameterizedTest
  @ValueSource(ints = {3, 4})
  @DisplayName("Vencimientos posteriores no repiten el aviso")
  void should_keep_retrying_without_repeating_warning_when_third_timeout_has_passed(int retries) {
    CheckoutSaga saga = issuing(retries);
    saga.pullCommands();
    saga.pullEvents();
    Instant deadline = saga.deadline().orElseThrow();

    saga.on(new CheckoutTimeout(SAGA_ID), deadline);

    assertThat(saga.state()).isEqualTo(CheckoutState.ISSUING_INVOICE);
    assertThat(saga.retries()).isEqualTo(retries + 1);
    assertThat(saga.deadline()).contains(deadline.plus(INVOICE_TIMEOUT));
    assertThat(saga.pullCommands())
        .containsExactly(new CheckoutCommand.IssueInvoice(SAGA_ID, ORDER_ID, TOTAL, EUR));
    assertThat(saga.pullEvents()).isEmpty();
  }

  @Test
  @DisplayName("Contador de reintentos se satura sin overflow")
  void should_saturate_retries_without_overflow_when_timeout_expires_at_maximum() {
    CheckoutSaga saga = issuing(Integer.MAX_VALUE);
    saga.pullCommands();
    saga.pullEvents();
    Instant deadline = saga.deadline().orElseThrow();

    saga.on(new CheckoutTimeout(SAGA_ID), deadline);

    assertThat(saga.state()).isEqualTo(CheckoutState.ISSUING_INVOICE);
    assertThat(saga.retries()).isEqualTo(Integer.MAX_VALUE);
    assertThat(saga.deadline()).contains(deadline.plus(INVOICE_TIMEOUT));
    assertThat(saga.pullCommands())
        .containsExactly(new CheckoutCommand.IssueInvoice(SAGA_ID, ORDER_ID, TOTAL, EUR));
    assertThat(saga.pullEvents()).isEmpty();
  }

  @ParameterizedTest
  @MethodSource("waitingInvoice")
  @DisplayName("Vencimiento de factura no produce compensación")
  void should_never_compensate_when_invoice_timeout_expires_or_reply_is_out_of_state(
      CheckoutSaga saga) {
    saga.pullCommands();
    saga.pullEvents();
    Instant deadline = saga.deadline().orElseThrow();

    saga.on(new CheckoutTimeout(SAGA_ID), deadline);
    saga.on(new CheckoutReply.PaymentCaptured(SAGA_ID), deadline.plusSeconds(1));

    assertThat(saga.state()).isEqualTo(CheckoutState.ISSUING_INVOICE);
    assertThat(saga.reason()).isEmpty();
    assertThat(saga.compensationStep()).isEmpty();
    assertNoCompensation(saga);
  }

  static Stream<CheckoutSaga> waitingInvoice() {
    return Stream.of(issuing(0), issuing(2), issuing(3), issuing(Integer.MAX_VALUE));
  }

  private static CheckoutSaga capturing() {
    CheckoutSaga saga = CheckoutSagaFixture.placed();
    saga.pullCommands();
    saga.on(new CheckoutReply.StockReserved(SAGA_ID), NOW);
    saga.pullCommands();
    saga.pullEvents();
    return saga;
  }

  private static CheckoutSaga completing(int retries) {
    CheckoutSaga saga = issuing(retries);
    saga.on(new CheckoutReply.InvoiceIssued(SAGA_ID), NOW.plusSeconds(3));
    return saga;
  }

  private static List<CheckoutStep> steps(CheckoutSaga saga) {
    return saga.pullEvents().stream()
        .map(event -> ((OrderCheckoutProgressed) event).step())
        .toList();
  }

  private static void assertNoCompensation(CheckoutSaga saga) {
    assertThat(saga.pullCommands())
        .noneMatch(
            command ->
                command instanceof CheckoutCommand.RefundPayment
                    || command instanceof CheckoutCommand.ReleaseStock
                    || command instanceof CheckoutCommand.RejectOrder);
  }
}
