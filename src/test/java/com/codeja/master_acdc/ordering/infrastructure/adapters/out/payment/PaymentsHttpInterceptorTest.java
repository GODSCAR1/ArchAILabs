package com.codeja.master_acdc.ordering.infrastructure.adapters.out.payment;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.reset;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.codeja.master_acdc.ordering.domain.exception.PaymentTimeoutException;
import com.codeja.master_acdc.ordering.domain.exception.PaymentUnavailableException;
import com.codeja.master_acdc.ordering.domain.model.PaymentAttempt;
import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.math.BigDecimal;
import java.net.ConnectException;
import java.net.SocketTimeoutException;
import java.net.http.HttpConnectTimeoutException;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpRequest;
import org.springframework.http.HttpStatusCode;
import org.springframework.http.client.ClientHttpRequestExecution;
import org.springframework.http.client.ClientHttpResponse;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.security.oauth2.server.resource.authentication.JwtAuthenticationToken;
import org.springframework.web.client.ResourceAccessException;
import org.springframework.web.client.RestClientException;
import tools.jackson.databind.json.JsonMapper;

@ExtendWith(OutputCaptureExtension.class)
class PaymentsHttpInterceptorTest {
  private final PaymentsHttpInterceptor interceptor = new PaymentsHttpInterceptor(new JsonMapper());
  private final HttpRequest request = mock(HttpRequest.class);
  private final ClientHttpRequestExecution execution = mock(ClientHttpRequestExecution.class);
  private final ClientHttpResponse response = mock(ClientHttpResponse.class);
  private final PaymentsClient client = mock(PaymentsClient.class);
  private final PaymentsAdapter adapter = new PaymentsAdapter(client);

  @AfterEach
  void clearSecurity() {
    SecurityContextHolder.clearContext();
  }

  @Test
  @DisplayName("Se exige un JWT autenticado antes de enviar")
  void should_reject_request_when_jwt_is_missing_or_unauthenticated() throws IOException {
    assertThatThrownBy(() -> interceptor.intercept(request, new byte[0], execution))
        .isInstanceOf(IllegalStateException.class);
    var jwt = mock(JwtAuthenticationToken.class);
    SecurityContextHolder.getContext().setAuthentication(jwt);
    assertThatThrownBy(() -> interceptor.intercept(request, new byte[0], execution))
        .isInstanceOf(IllegalStateException.class);
    verify(execution, never()).execute(any(), any());
  }

  @Test
  @DisplayName("Los rechazos desconocidos o ilegibles se cierran sin registrar el cuerpo")
  void should_close_response_when_decline_body_is_unknown_or_unreadable(CapturedOutput output)
      throws IOException {
    authenticate();
    when(request.getHeaders()).thenReturn(new HttpHeaders());
    when(execution.execute(any(), any())).thenReturn(response);
    when(response.getStatusCode()).thenReturn(HttpStatusCode.valueOf(402));
    when(response.getBody())
        .thenReturn(
            new ByteArrayInputStream(
                "{\"type\":\"private-marker\"}".getBytes(StandardCharsets.UTF_8)))
        .thenThrow(new IOException("private-marker"));
    assertThatThrownBy(() -> interceptor.intercept(request, new byte[0], execution))
        .isInstanceOf(PaymentDeclinedResponse.class);
    assertThat(output).contains("HTTP 402").doesNotContain("private-marker");
    verify(response).close();
    assertThatThrownBy(() -> interceptor.intercept(request, new byte[0], execution))
        .isInstanceOf(PaymentDeclinedResponse.class);
    assertThat(output).doesNotContain("private-marker");
  }

  @Test
  @DisplayName("Un error HTTP cierra la respuesta y se traduce a indisponibilidad")
  void should_close_response_when_gateway_returns_server_error() throws IOException {
    authenticate();
    when(request.getHeaders()).thenReturn(new HttpHeaders());
    when(execution.execute(any(), any())).thenReturn(response);
    when(response.getStatusCode()).thenReturn(HttpStatusCode.valueOf(500));
    assertThatThrownBy(() -> interceptor.intercept(request, new byte[0], execution))
        .isInstanceOf(PaymentUnavailableException.class);
    verify(response).close();
  }

  @Test
  @DisplayName("Los timeouts anidados de conexión y lectura se traducen a timeout")
  void should_report_timeout_when_connection_or_read_times_out() {
    for (var cause :
        new IOException[] {
          new SocketTimeoutException(), new HttpConnectTimeoutException("timeout")
        }) {
      reset(client);
      when(client.authorize(any(), any()))
          .thenThrow(new ResourceAccessException("failure", new IOException("wrapped", cause)));
      assertThatThrownBy(this::authorize).isInstanceOf(PaymentTimeoutException.class);
    }
  }

  @Test
  @DisplayName("Los fallos de conexión y decodificación se traducen a indisponibilidad")
  void should_report_unavailable_when_connection_or_decoding_fails() {
    when(client.authorize(any(), any()))
        .thenThrow(new ResourceAccessException("failure", new ConnectException()))
        .thenThrow(new RestClientException("invalid response"));
    assertThatThrownBy(this::authorize).isInstanceOf(PaymentUnavailableException.class);
    assertThatThrownBy(this::authorize).isInstanceOf(PaymentUnavailableException.class);
  }

  private void authenticate() {
    var token = mock(Jwt.class);
    when(token.getTokenValue()).thenReturn("test-bearer");
    SecurityContextHolder.getContext()
        .setAuthentication(new JwtAuthenticationToken(token, List.of()));
  }

  private void authorize() {
    adapter.authorize(UUID.randomUUID(), new PaymentAttempt(BigDecimal.ONE, 0));
  }
}
