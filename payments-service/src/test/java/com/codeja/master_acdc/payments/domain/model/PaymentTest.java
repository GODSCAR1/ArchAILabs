package com.codeja.master_acdc.payments.domain.model;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.codeja.master_acdc.payments.domain.event.PaymentCaptured;
import com.codeja.master_acdc.payments.domain.event.PaymentDeclined;
import com.codeja.master_acdc.payments.domain.event.PaymentRefunded;
import com.codeja.master_acdc.payments.domain.exception.InvalidPaymentException;
import com.codeja.master_acdc.payments.domain.exception.PaymentConflictException;
import java.math.BigDecimal;
import java.time.Instant;
import java.util.UUID;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

class PaymentTest {
  private static final UUID SAGA = UUID.fromString("713be12a-bf25-40d8-9297-309c3f670932");
  private static final UUID ORDER = UUID.fromString("1f0a0fbb-2f6a-4b6e-9b42-6f6c2b8f5c11");
  private static final UUID OTHER_ORDER = UUID.fromString("2f0a0fbb-2f6a-4b6e-9b42-6f6c2b8f5c12");
  private static final Instant NOW = Instant.parse("2031-04-01T10:00:00Z");
  private static final BigDecimal TOTAL = new BigDecimal("10.00");

  @Test
  @DisplayName("Captura aprobada cobra el total fijado")
  void should_emit_captured_and_charge_when_capture_is_approved() {
    Payment payment = Payment.place(SAGA, ORDER, TOTAL, "EUR");

    payment.fixCaptureAmount(ORDER, TOTAL, "EUR");
    payment.recordCapture(CaptureOutcome.APPROVED, NOW);

    assertThat(payment.status()).isEqualTo(PaymentStatus.CAPTURED);
    assertThat(payment.charged()).isTrue();
    assertThat(payment.cancelledBeforeCapture()).isFalse();
    assertThat(payment.pullEvents()).containsExactly(new PaymentCaptured(SAGA, NOW));
  }

  @Test
  @DisplayName("Captura rechazada no cobra")
  void should_emit_declined_without_charge_when_capture_is_declined() {
    Payment payment = Payment.place(SAGA, ORDER, new BigDecimal("20.00"), "EUR");

    payment.recordCapture(CaptureOutcome.DECLINED, NOW);

    assertThat(payment.status()).isEqualTo(PaymentStatus.DECLINED);
    assertThat(payment.charged()).isFalse();
    assertThat(payment.pullEvents()).containsExactly(new PaymentDeclined(SAGA, NOW));
  }

  @Test
  @DisplayName("Sin respuesta no bloquea la compensación")
  void should_keep_uncertain_without_charge_when_capture_has_no_response() {
    Payment payment = Payment.place(SAGA, ORDER, new BigDecimal("30.00"), "EUR");

    payment.recordCapture(CaptureOutcome.NO_RESPONSE, NOW);

    assertThat(payment.status()).isEqualTo(PaymentStatus.CAPTURE_UNCERTAIN);
    assertThat(payment.charged()).isFalse();
    assertThat(payment.pullEvents()).isEmpty();
  }

  @Test
  @DisplayName("Cobro sin respuesta puede compensarse")
  void should_keep_uncertain_and_charged_when_capture_returns_captured_no_response() {
    Payment payment = Payment.place(SAGA, ORDER, new BigDecimal("40.00"), "EUR");

    payment.recordCapture(CaptureOutcome.CAPTURED_NO_RESPONSE, NOW);

    assertThat(payment.status()).isEqualTo(PaymentStatus.CAPTURE_UNCERTAIN);
    assertThat(payment.charged()).isTrue();
    assertThat(payment.pullEvents()).isEmpty();
    assertThat(payment.needsGatewayRefund()).isTrue();
  }

  @Test
  @DisplayName("Captura duplicada conserva un solo cobro")
  void should_repeat_captured_without_another_movement_when_capture_repeats() {
    Payment payment = Payment.place(SAGA, ORDER, TOTAL, "EUR");
    payment.recordCapture(CaptureOutcome.APPROVED, NOW);
    payment.pullEvents();

    payment.repeatCapture(NOW.plusSeconds(1));

    assertThat(payment.status()).isEqualTo(PaymentStatus.CAPTURED);
    assertThat(payment.charged()).isTrue();
    assertThat(payment.pullEvents()).containsExactly(new PaymentCaptured(SAGA, NOW.plusSeconds(1)));
  }

  @Test
  @DisplayName("Captura rechazada duplicada conserva el rechazo")
  void should_repeat_declined_without_another_movement_when_capture_repeats() {
    Payment payment = Payment.place(SAGA, ORDER, new BigDecimal("20.00"), "EUR");
    payment.recordCapture(CaptureOutcome.DECLINED, NOW);
    payment.pullEvents();

    payment.repeatCapture(NOW.plusSeconds(1));

    assertThat(payment.status()).isEqualTo(PaymentStatus.DECLINED);
    assertThat(payment.charged()).isFalse();
    assertThat(payment.pullEvents()).containsExactly(new PaymentDeclined(SAGA, NOW.plusSeconds(1)));
  }

  @Test
  @DisplayName("Captura incierta duplicada mantiene el silencio")
  void should_keep_silence_when_uncertain_capture_repeats() {
    Payment payment = Payment.place(SAGA, ORDER, new BigDecimal("30.00"), "EUR");
    payment.recordCapture(CaptureOutcome.NO_RESPONSE, NOW);
    payment.pullEvents();

    payment.repeatCapture(NOW.plusSeconds(1));

    assertThat(payment.status()).isEqualTo(PaymentStatus.CAPTURE_UNCERTAIN);
    assertThat(payment.pullEvents()).isEmpty();
  }

  @Test
  @DisplayName("Compensación normal anula el cobro")
  void should_emit_refunded_and_keep_history_when_refund_follows_a_capture() {
    Payment payment = Payment.place(SAGA, ORDER, TOTAL, "EUR");
    payment.recordCapture(CaptureOutcome.APPROVED, NOW);
    payment.pullEvents();

    payment.refund(ORDER, NOW.plusSeconds(1));

    assertThat(payment.status()).isEqualTo(PaymentStatus.REFUNDED);
    assertThat(payment.charged()).isTrue();
    assertThat(payment.cancelledBeforeCapture()).isFalse();
    assertThat(payment.pullEvents()).containsExactly(new PaymentRefunded(SAGA, NOW.plusSeconds(1)));
  }

  @Test
  @DisplayName("Compensación antes de la acción deja una marca")
  void should_refund_without_gateway_when_refund_precedes_capture() {
    Payment payment = Payment.place(SAGA, ORDER, null, null);

    assertThat(payment.needsGatewayRefund()).isFalse();
    payment.refund(ORDER, NOW);

    assertThat(payment.status()).isEqualTo(PaymentStatus.REFUNDED);
    assertThat(payment.cancelledBeforeCapture()).isTrue();
    assertThat(payment.charged()).isFalse();
    assertThat(payment.pullEvents()).containsExactly(new PaymentRefunded(SAGA, NOW));
  }

  @Test
  @DisplayName("Compensación duplicada responde sin otra anulación")
  void should_emit_refunded_again_when_refund_repeats() {
    Payment payment = Payment.place(SAGA, ORDER, TOTAL, "EUR");
    payment.recordCapture(CaptureOutcome.APPROVED, NOW);
    payment.refund(ORDER, NOW);

    assertThat(payment.needsGatewayRefund()).isFalse();
    payment.pullEvents();
    payment.refund(ORDER, NOW.plusSeconds(1));

    assertThat(payment.pullEvents()).containsExactly(new PaymentRefunded(SAGA, NOW.plusSeconds(1)));
  }

  @Test
  @DisplayName("Compensación de un rechazo no llama a la pasarela")
  void should_refund_without_gateway_when_capture_was_declined() {
    Payment payment = Payment.place(SAGA, ORDER, new BigDecimal("20.00"), "EUR");
    payment.recordCapture(CaptureOutcome.DECLINED, NOW);

    assertThat(payment.needsGatewayRefund()).isFalse();
    payment.refund(ORDER, NOW);

    assertThat(payment.status()).isEqualTo(PaymentStatus.REFUNDED);
    assertThat(payment.charged()).isFalse();
    assertThat(payment.cancelledBeforeCapture()).isTrue();
  }

  @Test
  @DisplayName("Acción tardía después de la compensación no cobra")
  void should_decline_when_capture_arrives_after_refund() {
    Payment payment = Payment.place(SAGA, ORDER, null, null);
    payment.refund(ORDER, NOW);
    payment.pullEvents();

    payment.fixCaptureAmount(ORDER, TOTAL, "EUR");
    payment.repeatCapture(NOW.plusSeconds(1));

    assertThat(payment.status()).isEqualTo(PaymentStatus.REFUNDED);
    assertThat(payment.cancelledBeforeCapture()).isTrue();
    assertThat(payment.charged()).isFalse();
    assertThat(payment.total()).contains(TOTAL);
    assertThat(payment.pullEvents()).containsExactly(new PaymentDeclined(SAGA, NOW.plusSeconds(1)));
  }

  @Test
  @DisplayName("Captura repetida después de anular un cobro no lo recrea")
  void should_decline_without_recreating_charge_when_capture_repeats_after_refund() {
    Payment payment = Payment.place(SAGA, ORDER, TOTAL, "EUR");
    payment.recordCapture(CaptureOutcome.APPROVED, NOW);
    payment.refund(ORDER, NOW);
    payment.pullEvents();

    payment.repeatCapture(NOW.plusSeconds(1));

    assertThat(payment.status()).isEqualTo(PaymentStatus.REFUNDED);
    assertThat(payment.charged()).isTrue();
    assertThat(payment.pullEvents()).containsExactly(new PaymentDeclined(SAGA, NOW.plusSeconds(1)));
  }

  @Test
  @DisplayName("Saga con datos distintos conserva el pago original")
  void should_conflict_when_order_or_amount_differs_from_the_stored_payment() {
    Payment payment = Payment.place(SAGA, ORDER, TOTAL, "EUR");

    assertThatThrownBy(() -> payment.fixCaptureAmount(OTHER_ORDER, TOTAL, "EUR"))
        .isInstanceOf(PaymentConflictException.class);
    assertThatThrownBy(() -> payment.fixCaptureAmount(ORDER, new BigDecimal("11.00"), "EUR"))
        .isInstanceOf(PaymentConflictException.class);
    assertThatThrownBy(() -> payment.fixCaptureAmount(ORDER, TOTAL, "USD"))
        .isInstanceOf(PaymentConflictException.class);
    assertThatThrownBy(() -> payment.refund(OTHER_ORDER, NOW))
        .isInstanceOf(PaymentConflictException.class);
  }

  @Test
  @DisplayName("Una repetición con la misma escala numérica no es un conflicto")
  void should_accept_numeric_equality_when_repeated_amount_changes_scale() {
    Payment payment = Payment.place(SAGA, ORDER, new BigDecimal("1.23"), "EUR");

    payment.fixCaptureAmount(ORDER, new BigDecimal("1.2300"), "EUR");

    assertThat(payment.total()).contains(new BigDecimal("1.23"));
  }

  @Test
  @DisplayName("La captura acepta cero y el máximo contractual")
  void should_accept_zero_and_maximum_when_capture_amount_is_contractual() {
    Payment zero = Payment.place(SAGA, ORDER, BigDecimal.ZERO, "EUR");
    Payment maximum = Payment.place(SAGA, ORDER, Payment.MAX_TOTAL, "EUR");

    zero.recordCapture(CaptureOutcome.APPROVED, NOW);
    maximum.recordCapture(CaptureOutcome.APPROVED, NOW);

    assertThat(zero.status()).isEqualTo(PaymentStatus.CAPTURED);
    assertThat(maximum.status()).isEqualTo(PaymentStatus.CAPTURED);
  }

  @Test
  @DisplayName("El pago rechaza importes y monedas fuera del contrato")
  void should_reject_when_amount_is_outside_the_contract() {
    assertThatThrownBy(() -> Payment.place(SAGA, ORDER, new BigDecimal("-0.01"), "EUR"))
        .isInstanceOf(InvalidPaymentException.class);
    assertThatThrownBy(
            () -> Payment.place(SAGA, ORDER, new BigDecimal("100000000000000000.00"), "EUR"))
        .isInstanceOf(InvalidPaymentException.class);
    assertThatThrownBy(() -> Payment.place(SAGA, ORDER, new BigDecimal("1.001"), "EUR"))
        .isInstanceOf(InvalidPaymentException.class);
    assertThatThrownBy(() -> Payment.place(SAGA, ORDER, TOTAL, "eur"))
        .isInstanceOf(InvalidPaymentException.class);
    assertThatThrownBy(() -> Payment.place(SAGA, ORDER, TOTAL, null))
        .isInstanceOf(InvalidPaymentException.class);
    assertThatThrownBy(() -> Payment.place(SAGA, ORDER, null, "EUR"))
        .isInstanceOf(InvalidPaymentException.class);
  }

  @Test
  @DisplayName("Los eventos se publican una sola vez")
  void should_clear_events_when_they_are_pulled() {
    Payment payment = Payment.place(SAGA, ORDER, TOTAL, "EUR");
    payment.recordCapture(CaptureOutcome.APPROVED, NOW);

    assertThat(payment.pullEvents()).hasSize(1);
    assertThat(payment.pullEvents()).isEmpty();
  }
}
