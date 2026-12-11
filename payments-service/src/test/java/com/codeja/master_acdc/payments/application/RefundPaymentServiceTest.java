package com.codeja.master_acdc.payments.application;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.codeja.master_acdc.payments.application.port.PaymentDetail;
import com.codeja.master_acdc.payments.application.port.RefundPaymentCommand;
import com.codeja.master_acdc.payments.application.port.RefundStart;
import com.codeja.master_acdc.payments.domain.event.PaymentEvent;
import com.codeja.master_acdc.payments.domain.event.PaymentRefunded;
import com.codeja.master_acdc.payments.domain.exception.PaymentConflictException;
import com.codeja.master_acdc.payments.domain.model.CaptureOutcome;
import com.codeja.master_acdc.payments.domain.model.Payment;
import com.codeja.master_acdc.payments.domain.model.PaymentStatus;
import com.codeja.master_acdc.payments.domain.port.PaymentRepository;
import com.codeja.master_acdc.payments.domain.port.PublishPaymentEvents;
import java.math.BigDecimal;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

class RefundPaymentServiceTest {
  private static final UUID SAGA = UUID.fromString("713be12a-bf25-40d8-9297-309c3f670932");
  private static final UUID ORDER = UUID.fromString("1f0a0fbb-2f6a-4b6e-9b42-6f6c2b8f5c11");
  private static final UUID OTHER_ORDER = UUID.fromString("2f0a0fbb-2f6a-4b6e-9b42-6f6c2b8f5c12");
  private static final Instant NOW = Instant.parse("2031-04-01T10:00:00Z");
  private static final Clock CLOCK = Clock.fixed(NOW, ZoneOffset.UTC);
  private static final BigDecimal TOTAL = new BigDecimal("10.00");

  private final InMemoryPayments payments = new InMemoryPayments();
  private final RecordingEvents events = new RecordingEvents();
  private final RefundPaymentService service = new RefundPaymentService(payments, events, CLOCK);

  @Test
  @DisplayName("Compensación normal anula el cobro en dos tramos")
  void should_mark_refunding_and_publish_refunded_when_payment_was_captured() {
    payments.store(captured());

    RefundStart start = service.start(command(ORDER));

    assertThat(start.needsGateway()).isTrue();
    assertThat(start.total()).isEqualByComparingTo(TOTAL);
    assertThat(start.currency()).isEqualTo("EUR");
    assertThat(start.detail().status()).isEqualTo(PaymentStatus.REFUNDING);
    assertThat(events.published).isEmpty();

    PaymentDetail detail = service.complete(command(ORDER));

    assertThat(detail.status()).isEqualTo(PaymentStatus.REFUNDED);
    assertThat(events.published).containsExactly(new PaymentRefunded(SAGA, NOW));
  }

  @Test
  @DisplayName("Un reenvío retoma la devolución en curso con la misma clave")
  void should_resume_refunding_when_command_repeats() {
    payments.store(captured());
    service.start(command(ORDER));

    RefundStart repeated = service.start(command(ORDER));
    service.complete(command(ORDER));

    assertThat(repeated.needsGateway()).isTrue();
    assertThat(events.published).containsExactly(new PaymentRefunded(SAGA, NOW));
  }

  @Test
  @DisplayName("Compensación duplicada responde sin otra anulación")
  void should_refund_only_once_when_refund_repeats() {
    payments.store(captured());
    service.start(command(ORDER));
    service.complete(command(ORDER));
    events.published.clear();

    RefundStart repeated = service.start(command(ORDER));

    assertThat(repeated.needsGateway()).isFalse();
    assertThat(events.published).containsExactly(new PaymentRefunded(SAGA, NOW));
  }

  @Test
  @DisplayName("Compensación de un rechazo no llama a la pasarela")
  void should_publish_refunded_without_gateway_when_capture_was_declined() {
    Payment declined = Payment.place(SAGA, ORDER, new BigDecimal("20.00"), "EUR");
    declined.recordCapture(CaptureOutcome.DECLINED, NOW.minusSeconds(1));
    declined.pullEvents();
    payments.store(declined);

    RefundStart start = service.start(command(ORDER));

    assertThat(start.needsGateway()).isFalse();
    assertThat(events.published).containsExactly(new PaymentRefunded(SAGA, NOW));
  }

  @Test
  @DisplayName("Anulación de un pago no disponible no llama a la pasarela")
  void should_publish_refunded_without_gateway_when_payment_was_unavailable() {
    Payment unavailable = Payment.place(SAGA, ORDER, TOTAL, "EUR");
    unavailable.recordCapture(CaptureOutcome.GATEWAY_UNAVAILABLE, NOW.minusSeconds(1));
    unavailable.pullEvents();
    payments.store(unavailable);

    RefundStart start = service.start(command(ORDER));

    assertThat(start.needsGateway()).isFalse();
    assertThat(payments.stored.get(SAGA).status()).isEqualTo(PaymentStatus.REFUNDED);
    assertThat(payments.stored.get(SAGA).unavailableReason()).isEmpty();
    assertThat(events.published).containsExactly(new PaymentRefunded(SAGA, NOW));
  }

  @Test
  @DisplayName("Compensación antes de la acción deja una marca")
  void should_publish_refunded_without_gateway_when_payment_does_not_exist() {
    RefundStart start = service.start(command(ORDER));

    Payment payment = payments.stored.get(SAGA);
    assertThat(start.needsGateway()).isFalse();
    assertThat(payment.cancelledBeforeCapture()).isTrue();
    assertThat(payment.total()).isEmpty();
    assertThat(payment.status()).isEqualTo(PaymentStatus.REFUNDED);
    assertThat(events.published).containsExactly(new PaymentRefunded(SAGA, NOW));
  }

  @Test
  @DisplayName("Cobro sin respuesta puede compensarse")
  void should_refund_gateway_when_uncertain_capture_was_charged() {
    Payment uncertain = Payment.place(SAGA, ORDER, new BigDecimal("40.00"), "EUR");
    uncertain.recordCapture(CaptureOutcome.CAPTURED_NO_RESPONSE, NOW.minusSeconds(1));
    payments.store(uncertain);

    RefundStart start = service.start(command(ORDER));

    assertThat(start.needsGateway()).isTrue();
    assertThat(start.total()).isEqualByComparingTo("40.00");
  }

  @Test
  @DisplayName("Sin respuesta permite anular sin llamar a la pasarela")
  void should_publish_refunded_without_gateway_when_uncertain_capture_was_not_charged() {
    Payment uncertain = Payment.place(SAGA, ORDER, new BigDecimal("30.00"), "EUR");
    uncertain.recordCapture(CaptureOutcome.NO_RESPONSE, NOW.minusSeconds(1));
    payments.store(uncertain);

    RefundStart start = service.start(command(ORDER));

    assertThat(start.needsGateway()).isFalse();
    assertThat(events.published).containsExactly(new PaymentRefunded(SAGA, NOW));
  }

  @Test
  @DisplayName("Saga con datos distintos conserva el pago original")
  void should_conflict_without_calling_gateway_when_order_differs() {
    payments.store(captured());
    events.published.clear();

    assertThatThrownBy(() -> service.start(command(OTHER_ORDER)))
        .isInstanceOf(PaymentConflictException.class);
    assertThat(events.published).isEmpty();
    assertThat(payments.stored.get(SAGA).status()).isEqualTo(PaymentStatus.CAPTURED);
  }

  private Payment captured() {
    Payment payment = Payment.place(SAGA, ORDER, TOTAL, "EUR");
    payment.recordCapture(CaptureOutcome.APPROVED, NOW.minusSeconds(1));
    payment.pullEvents();
    return payment;
  }

  private static RefundPaymentCommand command(UUID orderId) {
    return new RefundPaymentCommand(SAGA, orderId);
  }

  private static final class RecordingEvents implements PublishPaymentEvents {
    private final List<PaymentEvent> published = new ArrayList<>();

    @Override
    public void publish(List<PaymentEvent> events) {
      published.addAll(events);
    }
  }

  private static final class InMemoryPayments implements PaymentRepository {
    private final Map<UUID, Payment> stored = new HashMap<>();

    @Override
    public Payment saveWithLock(Payment candidate) {
      return stored.computeIfAbsent(candidate.id(), ignored -> candidate);
    }

    @Override
    public void save(Payment payment) {
      stored.put(payment.id(), payment);
    }

    private void store(Payment payment) {
      stored.put(payment.id(), payment);
    }
  }
}
