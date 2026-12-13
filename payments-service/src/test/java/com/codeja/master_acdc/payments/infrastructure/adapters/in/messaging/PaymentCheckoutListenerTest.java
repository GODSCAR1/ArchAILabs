package com.codeja.master_acdc.payments.infrastructure.adapters.in.messaging;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.codeja.master_acdc.payments.application.port.CapturePaymentCommand;
import com.codeja.master_acdc.payments.application.port.CapturePaymentUseCase;
import com.codeja.master_acdc.payments.application.port.PaymentDetail;
import com.codeja.master_acdc.payments.application.port.RefundPaymentCommand;
import com.codeja.master_acdc.payments.application.port.RefundPaymentUseCase;
import com.codeja.master_acdc.payments.domain.exception.PaymentConflictException;
import com.codeja.master_acdc.payments.domain.model.Payment;
import com.codeja.master_acdc.payments.domain.model.PaymentStatus;
import io.micrometer.tracing.Span;
import io.micrometer.tracing.Tracer;
import java.math.BigDecimal;
import java.util.UUID;
import org.apache.kafka.clients.consumer.ConsumerRecord;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.DeserializationFeature;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

class PaymentCheckoutListenerTest {
  private static final String SAGA = "713be12a-bf25-40d8-9297-309c3f670932";
  private static final String ORDER = "1f0a0fbb-2f6a-4b6e-9b42-6f6c2b8f5c11";
  private static final JsonMapper JSON =
      JsonMapper.builder().enable(DeserializationFeature.USE_BIG_DECIMAL_FOR_FLOATS).build();

  private CapturePaymentCommand captured;
  private RefundPaymentCommand refunded;
  private PaymentConflictException captureConflict;

  private final PaymentCheckoutListener listener =
      new PaymentCheckoutListener(
          new CapturePaymentUseCase() {
            @Override
            public PaymentDetail capture(CapturePaymentCommand command) {
              if (captureConflict != null) {
                throw captureConflict;
              }
              captured = command;
              return detail();
            }
          },
          new RefundPaymentUseCase() {
            @Override
            public PaymentDetail refund(RefundPaymentCommand command) {
              refunded = command;
              return detail();
            }
          },
          Tracer.NOOP);

  @Test
  @DisplayName("Un CapturePayment válido llama al caso de uso con el importe exacto")
  void should_call_capture_when_command_is_capture() {
    listener.onCheckoutCommand(record(capture("25.30"), SAGA));

    assertThat(captured.sagaId()).isEqualTo(UUID.fromString(SAGA));
    assertThat(captured.orderId()).isEqualTo(UUID.fromString(ORDER));
    assertThat(captured.total()).isEqualByComparingTo(new BigDecimal("25.30"));
    assertThat(captured.currency()).isEqualTo("EUR");
    assertThat(refunded).isNull();
  }

  @Test
  @DisplayName("La captura conserva el máximo contractual sin truncar")
  void should_pass_exact_maximum_when_capture_total_is_contractual() {
    listener.onCheckoutCommand(record(capture("99999999999999999.99"), SAGA));

    assertThat(captured.total()).isEqualByComparingTo(Payment.MAX_TOTAL);
    assertThat(captured.total().toPlainString()).isEqualTo("99999999999999999.99");
  }

  @Test
  @DisplayName("Un RefundPayment válido llama al caso de uso de anulación")
  void should_call_refund_when_command_is_refund() {
    listener.onCheckoutCommand(record(refund(), SAGA));

    assertThat(refunded.sagaId()).isEqualTo(UUID.fromString(SAGA));
    assertThat(refunded.orderId()).isEqualTo(UUID.fromString(ORDER));
    assertThat(captured).isNull();
  }

  @Test
  @DisplayName("Saga con datos distintos conserva el pago original")
  void should_reject_when_use_case_reports_a_conflict() {
    captureConflict = new PaymentConflictException(UUID.fromString(SAGA), "different total");

    assertThatThrownBy(() -> listener.onCheckoutCommand(record(capture("25.30"), SAGA)))
        .isInstanceOf(PaymentCheckoutCommandRejectedException.class);
  }

  @Test
  @DisplayName("Comando inválido va al DLT sin cambios")
  void should_reject_when_envelope_is_invalid() {
    assertThatThrownBy(() -> listener.onCheckoutCommand(record(null, SAGA)))
        .isInstanceOf(PaymentCheckoutCommandRejectedException.class);
    assertThatThrownBy(() -> listener.onCheckoutCommand(record(capture("25.30"), "other-key")))
        .isInstanceOf(PaymentCheckoutCommandRejectedException.class);
  }

  private static ConsumerRecord<String, JsonNode> record(JsonNode value, String key) {
    return new ConsumerRecord<>(PaymentCheckoutListener.TOPIC, 0, 0L, key, value);
  }

  @Test
  @DisplayName("Captura correlaciona pedido con método card")
  void should_tag_order_and_card_when_capture_runs() {
    Tracer tracer = mock(Tracer.class);
    Span span = mock(Span.class);
    when(tracer.nextSpan()).thenReturn(span);
    when(span.name(anyString())).thenReturn(span);
    when(span.tag(anyString(), anyString())).thenReturn(span);
    when(span.start()).thenReturn(span);
    when(tracer.withSpan(span)).thenReturn(mock(Tracer.SpanInScope.class));
    PaymentCheckoutListener traced =
        new PaymentCheckoutListener(command -> detail(), mock(RefundPaymentUseCase.class), tracer);

    traced.onCheckoutCommand(record(capture("25.30"), SAGA));

    verify(span).tag("order.id", ORDER);
    verify(span).tag("payment.method", "card");
    verify(span).end();
  }

  private static JsonNode capture(String total) {
    return JSON.readTree(
        """
        {
          "eventId": "0c5d1f8e-2a4b-4c6d-8e0f-1a2b3c4d5e03",
          "type": "CapturePayment",
          "version": 1,
          "occurredAt": "2026-12-05T10:15:30Z",
          "sagaId": "713be12a-bf25-40d8-9297-309c3f670932",
          "orderId": "1f0a0fbb-2f6a-4b6e-9b42-6f6c2b8f5c11",
          "payload": {
            "total": %s,
            "currency": "EUR"
          }
        }
        """
            .formatted(total));
  }

  private static JsonNode refund() {
    return JSON.readTree(
        """
        {
          "eventId": "0c5d1f8e-2a4b-4c6d-8e0f-1a2b3c4d5e04",
          "type": "RefundPayment",
          "version": 1,
          "occurredAt": "2026-12-05T10:15:30Z",
          "sagaId": "713be12a-bf25-40d8-9297-309c3f670932",
          "orderId": "1f0a0fbb-2f6a-4b6e-9b42-6f6c2b8f5c11",
          "payload": {}
        }
        """);
  }

  private static PaymentDetail detail() {
    return new PaymentDetail(
        UUID.fromString(SAGA), UUID.fromString(ORDER), PaymentStatus.CAPTURED, true);
  }
}
