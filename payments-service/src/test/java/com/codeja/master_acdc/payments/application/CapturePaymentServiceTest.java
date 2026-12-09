package com.codeja.master_acdc.payments.application;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.codeja.master_acdc.payments.application.port.CapturePaymentCommand;
import com.codeja.master_acdc.payments.application.port.PaymentDetail;
import com.codeja.master_acdc.payments.domain.event.PaymentCaptured;
import com.codeja.master_acdc.payments.domain.event.PaymentDeclined;
import com.codeja.master_acdc.payments.domain.event.PaymentEvent;
import com.codeja.master_acdc.payments.domain.exception.PaymentConflictException;
import com.codeja.master_acdc.payments.domain.model.CaptureOutcome;
import com.codeja.master_acdc.payments.domain.model.Payment;
import com.codeja.master_acdc.payments.domain.model.PaymentStatus;
import com.codeja.master_acdc.payments.domain.port.PaymentGateway;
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

class CapturePaymentServiceTest {
  private static final UUID SAGA = UUID.fromString("713be12a-bf25-40d8-9297-309c3f670932");
  private static final UUID ORDER = UUID.fromString("1f0a0fbb-2f6a-4b6e-9b42-6f6c2b8f5c11");
  private static final UUID OTHER_ORDER = UUID.fromString("2f0a0fbb-2f6a-4b6e-9b42-6f6c2b8f5c12");
  private static final Instant NOW = Instant.parse("2031-04-01T10:00:00Z");
  private static final Clock CLOCK = Clock.fixed(NOW, ZoneOffset.UTC);
  private static final BigDecimal TOTAL = new BigDecimal("10.00");

  private final InMemoryPayments payments = new InMemoryPayments();
  private final FakeGateway gateway = new FakeGateway();
  private final RecordingEvents events = new RecordingEvents();
  private final CapturePaymentService service =
      new CapturePaymentService(payments, gateway, events, CLOCK);

  @Test
  @DisplayName("Captura aprobada cobra el total fijado")
  void should_capture_and_publish_captured_when_gateway_approves() {
    PaymentDetail detail = service.capture(command(TOTAL, "EUR"));

    assertThat(gateway.captures).isEqualTo(1);
    assertThat(detail.status()).isEqualTo(PaymentStatus.CAPTURED);
    assertThat(detail.charged()).isTrue();
    assertThat(events.published).containsExactly(new PaymentCaptured(SAGA, NOW));
  }

  @Test
  @DisplayName("Captura rechazada no cobra")
  void should_publish_declined_without_charge_when_gateway_declines() {
    gateway.outcome = CaptureOutcome.DECLINED;

    PaymentDetail detail = service.capture(command(new BigDecimal("20.00"), "EUR"));

    assertThat(detail.status()).isEqualTo(PaymentStatus.DECLINED);
    assertThat(detail.charged()).isFalse();
    assertThat(events.published).containsExactly(new PaymentDeclined(SAGA, NOW));
  }

  @Test
  @DisplayName("Sin respuesta no bloquea la compensación")
  void should_publish_nothing_when_gateway_does_not_respond() {
    gateway.outcome = CaptureOutcome.NO_RESPONSE;

    PaymentDetail detail = service.capture(command(new BigDecimal("30.00"), "EUR"));

    assertThat(detail.status()).isEqualTo(PaymentStatus.CAPTURE_UNCERTAIN);
    assertThat(detail.charged()).isFalse();
    assertThat(events.published).isEmpty();
  }

  @Test
  @DisplayName("Captura duplicada conserva un solo cobro")
  void should_not_call_gateway_again_when_capture_repeats() {
    service.capture(command(TOTAL, "EUR"));

    service.capture(command(TOTAL, "EUR"));

    assertThat(gateway.captures).isEqualTo(1);
    assertThat(events.published)
        .containsExactly(new PaymentCaptured(SAGA, NOW), new PaymentCaptured(SAGA, NOW));
  }

  @Test
  @DisplayName("Captura incierta duplicada mantiene el silencio")
  void should_keep_silence_when_uncertain_capture_repeats() {
    gateway.outcome = CaptureOutcome.CAPTURED_NO_RESPONSE;
    service.capture(command(new BigDecimal("40.00"), "EUR"));

    service.capture(command(new BigDecimal("40.00"), "EUR"));

    assertThat(gateway.captures).isEqualTo(1);
    assertThat(events.published).isEmpty();
  }

  @Test
  @DisplayName("Acción tardía después de la compensación no cobra")
  void should_decline_when_capture_arrives_after_the_saga_was_refunded() {
    Payment refunded = Payment.place(SAGA, ORDER, null, null);
    refunded.refund(ORDER, NOW.minusSeconds(1));
    refunded.pullEvents();
    payments.store(refunded);

    PaymentDetail detail = service.capture(command(TOTAL, "EUR"));

    assertThat(gateway.captures).isZero();
    assertThat(detail.status()).isEqualTo(PaymentStatus.REFUNDED);
    assertThat(detail.charged()).isFalse();
    assertThat(events.published).containsExactly(new PaymentDeclined(SAGA, NOW));
  }

  @Test
  @DisplayName("Saga con datos distintos conserva el pago original")
  void should_conflict_without_calling_gateway_when_stored_amount_differs() {
    service.capture(command(TOTAL, "EUR"));
    events.published.clear();

    assertThatThrownBy(() -> service.capture(command(new BigDecimal("11.00"), "EUR")))
        .isInstanceOf(PaymentConflictException.class);
    assertThat(gateway.captures).isEqualTo(1);
    assertThat(events.published).isEmpty();
  }

  @Test
  @DisplayName("Una saga con otro pedido no se reutiliza")
  void should_conflict_without_calling_gateway_when_order_differs() {
    service.capture(command(TOTAL, "EUR"));
    events.published.clear();

    assertThatThrownBy(
            () -> service.capture(new CapturePaymentCommand(SAGA, OTHER_ORDER, TOTAL, "EUR")))
        .isInstanceOf(PaymentConflictException.class);
    assertThat(gateway.captures).isEqualTo(1);
    assertThat(events.published).isEmpty();
  }

  private static CapturePaymentCommand command(BigDecimal total, String currency) {
    return new CapturePaymentCommand(SAGA, ORDER, total, currency);
  }

  private static final class FakeGateway implements PaymentGateway {
    private CaptureOutcome outcome = CaptureOutcome.APPROVED;
    private int captures;

    @Override
    public CaptureOutcome capture(UUID sagaId, BigDecimal total, String currency) {
      captures++;
      return outcome;
    }

    @Override
    public void refund(UUID sagaId, BigDecimal total, String currency) {}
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
