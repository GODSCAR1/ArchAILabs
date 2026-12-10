package com.codeja.master_acdc.payments.infrastructure.adapters.out.gateway;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;

import com.codeja.master_acdc.payments.domain.model.CaptureOutcome;
import java.io.IOException;
import java.math.BigDecimal;
import java.net.ConnectException;
import java.net.SocketException;
import java.net.http.HttpConnectTimeoutException;
import java.net.http.HttpTimeoutException;
import java.util.UUID;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.mockito.ArgumentCaptor;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.web.client.HttpClientErrorException;
import org.springframework.web.client.HttpServerErrorException;
import org.springframework.web.client.ResourceAccessException;
import org.springframework.web.client.RestClientException;

class PaymentGatewayAdapterTest {
  private static final UUID SAGA = UUID.fromString("713be12a-bf25-40d8-9297-309c3f670932");
  private static final String CAPTURE_KEY = "capture-" + SAGA;
  private static final String REFUND_KEY = "refund-" + SAGA;

  private final PaymentGatewayClient client = mock(PaymentGatewayClient.class);
  private final PaymentGatewayAdapter adapter = new PaymentGatewayAdapter(client);

  @Test
  @DisplayName("Una captura de 10.00 aprobada devuelve APPROVED")
  void should_approve_when_gateway_answers_200() {
    assertThat(adapter.capture(SAGA, new BigDecimal("10.00"), "COP"))
        .isEqualTo(CaptureOutcome.APPROVED);

    verify(client).capture(CAPTURE_KEY, new PaymentGatewayClient.CaptureRequest("10.00", "COP"));
  }

  @Test
  @DisplayName("Una tarjeta rechazada (400) devuelve DECLINED")
  void should_decline_when_gateway_answers_400() {
    failCapture(badRequest());

    assertThat(adapter.capture(SAGA, new BigDecimal("20.00"), "COP"))
        .isEqualTo(CaptureOutcome.DECLINED);
  }

  @Test
  @DisplayName("Una captura no procesada (503) devuelve NO_RESPONSE")
  void should_report_no_response_when_gateway_answers_503() {
    failCapture(
        HttpServerErrorException.create(
            HttpStatus.SERVICE_UNAVAILABLE, "no procesada", HttpHeaders.EMPTY, new byte[0], null));

    assertThat(adapter.capture(SAGA, new BigDecimal("30.00"), "COP"))
        .isEqualTo(CaptureOutcome.NO_RESPONSE);
  }

  @ParameterizedTest
  @EnumSource(
      value = HttpStatus.class,
      names = {"INTERNAL_SERVER_ERROR", "BAD_GATEWAY", "GATEWAY_TIMEOUT"})
  @DisplayName("Cualquier otro 5xx puede haber cobrado: CAPTURED_NO_RESPONSE")
  void should_report_captured_without_response_when_gateway_answers_another_5xx(HttpStatus status) {
    failCapture(
        HttpServerErrorException.create(status, "error", HttpHeaders.EMPTY, new byte[0], null));

    assertThat(adapter.capture(SAGA, new BigDecimal("10.00"), "COP"))
        .isEqualTo(CaptureOutcome.CAPTURED_NO_RESPONSE);
  }

  @Test
  @DisplayName("Una conexión rechazada no salió de la petición: NO_RESPONSE")
  void should_report_no_response_when_connection_is_refused() {
    failCapture(new ResourceAccessException("refused", new ConnectException("refused")));

    assertThat(adapter.capture(SAGA, new BigDecimal("10.00"), "COP"))
        .isEqualTo(CaptureOutcome.NO_RESPONSE);
  }

  @Test
  @DisplayName("Un timeout de conexión no salió de la petición: NO_RESPONSE")
  void should_report_no_response_when_connect_times_out() {
    failCapture(
        new ResourceAccessException(
            "connect timeout", new HttpConnectTimeoutException("connect timeout")));

    assertThat(adapter.capture(SAGA, new BigDecimal("10.00"), "COP"))
        .isEqualTo(CaptureOutcome.NO_RESPONSE);
  }

  @Test
  @DisplayName("Una respuesta vacía salió de la petición: CAPTURED_NO_RESPONSE")
  void should_report_captured_without_response_when_response_is_empty() {
    failCapture(new ResourceAccessException("empty", new IOException("no response")));

    assertThat(adapter.capture(SAGA, new BigDecimal("40.00"), "COP"))
        .isEqualTo(CaptureOutcome.CAPTURED_NO_RESPONSE);
  }

  @Test
  @DisplayName("Un reset de la conexión salió de la petición: CAPTURED_NO_RESPONSE")
  void should_report_captured_without_response_when_connection_resets() {
    failCapture(new ResourceAccessException("reset", new SocketException("connection reset")));

    assertThat(adapter.capture(SAGA, new BigDecimal("10.00"), "COP"))
        .isEqualTo(CaptureOutcome.CAPTURED_NO_RESPONSE);
  }

  @Test
  @DisplayName("Un timeout de lectura salió de la petición: CAPTURED_NO_RESPONSE")
  void should_report_captured_without_response_when_read_times_out() {
    failCapture(new ResourceAccessException("read timeout", new HttpTimeoutException("read")));

    assertThat(adapter.capture(SAGA, new BigDecimal("10.00"), "COP"))
        .isEqualTo(CaptureOutcome.CAPTURED_NO_RESPONSE);
  }

  @Test
  @DisplayName("Una respuesta inesperada salió de la petición: CAPTURED_NO_RESPONSE")
  void should_report_captured_without_response_when_response_is_unexpected() {
    failCapture(new RestClientException("unexpected"));

    assertThat(adapter.capture(SAGA, new BigDecimal("10.00"), "COP"))
        .isEqualTo(CaptureOutcome.CAPTURED_NO_RESPONSE);
  }

  @Test
  @DisplayName("20.0 y 20.00 viajan con la misma escala y caen en el mismo resultado")
  void should_normalize_scale_when_amount_has_fewer_decimals() {
    failCapture(badRequest());

    assertThat(adapter.capture(SAGA, new BigDecimal("20.0"), "COP"))
        .isEqualTo(CaptureOutcome.DECLINED);
    assertThat(adapter.capture(SAGA, new BigDecimal("20.00"), "COP"))
        .isEqualTo(CaptureOutcome.DECLINED);

    ArgumentCaptor<PaymentGatewayClient.CaptureRequest> requests =
        ArgumentCaptor.forClass(PaymentGatewayClient.CaptureRequest.class);
    verify(client, times(2)).capture(eq(CAPTURE_KEY), requests.capture());
    assertThat(requests.getAllValues())
        .allSatisfy(request -> assertThat(request.amount()).isEqualTo("20.00"));
  }

  @Test
  @DisplayName("Una devolución aceptada llama al contrato con su clave")
  void should_refund_when_gateway_answers_200() {
    adapter.refund(SAGA, new BigDecimal("10.0"), "COP");

    verify(client).refund(REFUND_KEY, SAGA, new PaymentGatewayClient.RefundRequest("10.00", "COP"));
  }

  @Test
  @DisplayName("El fallo de transporte de una devolución se propaga")
  void should_propagate_transport_failure_when_refund_cannot_run() {
    doThrow(new ResourceAccessException("refused", new ConnectException("refused")))
        .when(client)
        .refund(anyString(), any(), any());

    assertThatThrownBy(() -> adapter.refund(SAGA, new BigDecimal("10.00"), "COP"))
        .isInstanceOf(ResourceAccessException.class);
  }

  private void failCapture(RuntimeException failure) {
    doThrow(failure).when(client).capture(anyString(), any());
  }

  private static HttpClientErrorException badRequest() {
    return HttpClientErrorException.create(
        HttpStatus.BAD_REQUEST, "declined", HttpHeaders.EMPTY, new byte[0], null);
  }
}
