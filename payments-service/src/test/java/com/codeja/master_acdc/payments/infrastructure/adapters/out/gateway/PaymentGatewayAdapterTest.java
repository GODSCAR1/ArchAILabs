package com.codeja.master_acdc.payments.infrastructure.adapters.out.gateway;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;

import com.codeja.master_acdc.payments.domain.exception.PaymentCapacityExceededException;
import com.codeja.master_acdc.payments.domain.exception.PaymentGatewayUnavailableException;
import com.codeja.master_acdc.payments.domain.model.CaptureOutcome;
import io.github.resilience4j.bulkhead.Bulkhead;
import io.github.resilience4j.bulkhead.BulkheadFullException;
import io.github.resilience4j.circuitbreaker.CallNotPermittedException;
import java.math.BigDecimal;
import java.net.ConnectException;
import java.net.SocketException;
import java.net.http.HttpTimeoutException;
import java.util.UUID;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.web.client.HttpClientErrorException;
import org.springframework.web.client.HttpServerErrorException;
import org.springframework.web.client.ResourceAccessException;

class PaymentGatewayAdapterTest {
  private static final UUID SAGA = UUID.fromString("713be12a-bf25-40d8-9297-309c3f670932");
  private static final String CAPTURE_KEY = "capture-" + SAGA;
  private static final String REFUND_KEY = "refund-" + SAGA;

  private final PaymentGatewayInvoker invoker = mock(PaymentGatewayInvoker.class);
  private final PaymentGatewayAdapter adapter = new PaymentGatewayAdapter(invoker);

  @Test
  @DisplayName("Una captura de 10.00 aprobada devuelve APPROVED")
  void should_approve_when_gateway_answers_200() {
    assertThat(adapter.capture(SAGA, new BigDecimal("10.00"), "COP"))
        .isEqualTo(CaptureOutcome.APPROVED);

    verify(invoker).capture(any(), eq(CAPTURE_KEY), eq("10.00"), eq("COP"));
  }

  @Test
  @DisplayName("Una tarjeta rechazada (400) devuelve DECLINED")
  void should_decline_when_gateway_answers_400() {
    failCapture(badRequest(), false);

    assertThat(adapter.capture(SAGA, new BigDecimal("20.00"), "COP"))
        .isEqualTo(CaptureOutcome.DECLINED);
  }

  @Test
  @DisplayName("Un 5xx tras los reintentos puede haber cobrado: CAPTURED_NO_RESPONSE")
  void should_report_captured_without_response_when_gateway_answers_5xx() {
    failCapture(
        HttpServerErrorException.create(
            HttpStatus.SERVICE_UNAVAILABLE, "no procesada", HttpHeaders.EMPTY, new byte[0], null),
        true);

    assertThat(adapter.capture(SAGA, new BigDecimal("30.00"), "COP"))
        .isEqualTo(CaptureOutcome.CAPTURED_NO_RESPONSE);
  }

  @Test
  @DisplayName("Una conexión rechazada no salió de la petición: NO_RESPONSE")
  void should_report_no_response_when_connection_is_refused() {
    failCapture(new ResourceAccessException("refused", new ConnectException("refused")), false);

    assertThat(adapter.capture(SAGA, new BigDecimal("10.00"), "COP"))
        .isEqualTo(CaptureOutcome.NO_RESPONSE);
  }

  @Test
  @DisplayName("Un timeout de lectura salió de la petición: CAPTURED_NO_RESPONSE")
  void should_report_captured_without_response_when_read_times_out() {
    failCapture(
        new ResourceAccessException("read timeout", new HttpTimeoutException("read")), true);

    assertThat(adapter.capture(SAGA, new BigDecimal("10.00"), "COP"))
        .isEqualTo(CaptureOutcome.CAPTURED_NO_RESPONSE);
  }

  @Test
  @DisplayName("Un reset de la conexión salió de la petición: CAPTURED_NO_RESPONSE")
  void should_report_captured_without_response_when_connection_resets() {
    failCapture(new ResourceAccessException("reset", new SocketException("reset")), true);

    assertThat(adapter.capture(SAGA, new BigDecimal("10.00"), "COP"))
        .isEqualTo(CaptureOutcome.CAPTURED_NO_RESPONSE);
  }

  @Test
  @DisplayName("El fallback de pasarela no disponible devuelve GATEWAY_UNAVAILABLE")
  void should_report_gateway_unavailable_when_circuit_rejects_the_call() {
    failCapture(new PaymentGatewayUnavailableException("open"), false);

    assertThat(adapter.capture(SAGA, new BigDecimal("10.00"), "COP"))
        .isEqualTo(CaptureOutcome.GATEWAY_UNAVAILABLE);
  }

  @Test
  @DisplayName("El fallback de capacidad excedida devuelve CAPACITY_EXCEEDED")
  void should_report_capacity_exceeded_when_bulkhead_rejects_the_call() {
    failCapture(new PaymentCapacityExceededException("full"), false);

    assertThat(adapter.capture(SAGA, new BigDecimal("10.00"), "COP"))
        .isEqualTo(CaptureOutcome.CAPACITY_EXCEEDED);
  }

  @Test
  @DisplayName("Un circuito abierto sin envío previo es pasarela no disponible")
  void should_report_gateway_unavailable_when_circuit_rejects_without_a_sent_request() {
    failCapture(callNotPermitted(), false);

    assertThat(adapter.capture(SAGA, new BigDecimal("10.00"), "COP"))
        .isEqualTo(CaptureOutcome.GATEWAY_UNAVAILABLE);
  }

  @Test
  @DisplayName("Un circuito abierto tras un envío previo es incierto")
  void should_report_captured_without_response_when_circuit_rejects_after_a_sent_request() {
    failCapture(callNotPermitted(), true);

    assertThat(adapter.capture(SAGA, new BigDecimal("10.00"), "COP"))
        .isEqualTo(CaptureOutcome.CAPTURED_NO_RESPONSE);
  }

  @Test
  @DisplayName("Un bulkhead lleno sin envío previo es capacidad excedida")
  void should_report_capacity_exceeded_when_bulkhead_rejects_without_a_sent_request() {
    failCapture(
        BulkheadFullException.createBulkheadFullException(Bulkhead.ofDefaults("paymentGateway")),
        false);

    assertThat(adapter.capture(SAGA, new BigDecimal("10.00"), "COP"))
        .isEqualTo(CaptureOutcome.CAPACITY_EXCEEDED);
  }

  @Test
  @DisplayName("Un bulkhead lleno tras un envío previo es incierto")
  void should_report_captured_without_response_when_bulkhead_rejects_after_a_sent_request() {
    failCapture(
        BulkheadFullException.createBulkheadFullException(Bulkhead.ofDefaults("paymentGateway")),
        true);

    assertThat(adapter.capture(SAGA, new BigDecimal("10.00"), "COP"))
        .isEqualTo(CaptureOutcome.CAPTURED_NO_RESPONSE);
  }

  @Test
  @DisplayName("20.0 y 20.00 viajan con la misma escala y caen en el mismo resultado")
  void should_normalize_scale_when_amount_has_fewer_decimals() {
    failCapture(badRequest(), false);

    assertThat(adapter.capture(SAGA, new BigDecimal("20.0"), "COP"))
        .isEqualTo(CaptureOutcome.DECLINED);
    assertThat(adapter.capture(SAGA, new BigDecimal("20.00"), "COP"))
        .isEqualTo(CaptureOutcome.DECLINED);

    ArgumentCaptor<String> amounts = ArgumentCaptor.forClass(String.class);
    verify(invoker, times(2)).capture(any(), eq(CAPTURE_KEY), amounts.capture(), eq("COP"));
    assertThat(amounts.getAllValues()).containsExactly("20.00", "20.00");
  }

  @Test
  @DisplayName("Una devolución aceptada llama al contrato con su clave")
  void should_refund_when_gateway_answers_200() {
    adapter.refund(SAGA, new BigDecimal("10.0"), "COP");

    verify(invoker).refund(REFUND_KEY, SAGA, "10.00", "COP");
  }

  @Test
  @DisplayName("El fallo de transporte de una devolución se propaga")
  void should_propagate_transport_failure_when_refund_cannot_run() {
    doThrow(new ResourceAccessException("refused", new ConnectException("refused")))
        .when(invoker)
        .refund(anyString(), any(), anyString(), anyString());

    assertThatThrownBy(() -> adapter.refund(SAGA, new BigDecimal("10.00"), "COP"))
        .isInstanceOf(ResourceAccessException.class);
  }

  private void failCapture(RuntimeException failure, boolean sent) {
    doAnswer(
            invocation -> {
              PaymentGatewayCallContext context = invocation.getArgument(0);
              if (sent) {
                context.markSent();
              }
              throw failure;
            })
        .when(invoker)
        .capture(any(), anyString(), anyString(), anyString());
  }

  private static CallNotPermittedException callNotPermitted() {
    return CallNotPermittedException.createCallNotPermittedException(
        io.github.resilience4j.circuitbreaker.CircuitBreaker.ofDefaults("paymentGateway"));
  }

  private static HttpClientErrorException badRequest() {
    return HttpClientErrorException.create(
        HttpStatus.BAD_REQUEST, "declined", HttpHeaders.EMPTY, new byte[0], null);
  }
}
