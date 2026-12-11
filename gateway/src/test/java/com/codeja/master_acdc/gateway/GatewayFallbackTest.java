package com.codeja.master_acdc.gateway;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.cloud.gateway.server.mvc.common.MvcUtils.CIRCUITBREAKER_EXECUTION_EXCEPTION_ATTR;

import io.github.resilience4j.circuitbreaker.CallNotPermittedException;
import io.github.resilience4j.circuitbreaker.CircuitBreaker;
import java.net.ConnectException;
import java.net.http.HttpTimeoutException;
import java.time.Duration;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;
import org.springframework.mock.web.MockHttpServletRequest;

class GatewayFallbackTest {
  private final GatewayFallbackController fallback =
      new GatewayFallbackController(Duration.ofSeconds(10));

  @Test
  @DisplayName("Timeout responde 504 con Retry-After")
  void should_respond_gateway_timeout_when_transport_timed_out() {
    var response = fallback.unavailable(requestWith(new HttpTimeoutException("late")));

    assertThat(response.getStatusCode()).isEqualTo(HttpStatus.GATEWAY_TIMEOUT);
    assertThat(response.getHeaders().getFirst("Retry-After")).isEqualTo("1");
    assertThat(response.getBody().getType().toString()).endsWith("/gateway-timeout");
  }

  @Test
  @DisplayName("Conexión fallida responde 503 con Retry-After")
  void should_respond_service_unavailable_when_connection_failed() {
    var response = fallback.unavailable(requestWith(new ConnectException("refused")));

    assertThat(response.getStatusCode()).isEqualTo(HttpStatus.SERVICE_UNAVAILABLE);
    assertThat(response.getHeaders().getFirst("Retry-After")).isEqualTo("1");
    assertThat(response.getBody().getType().toString()).endsWith("/service-unavailable");
  }

  @Test
  @DisplayName("Circuito abierto responde 503 con el tiempo que seguirá abierto")
  void should_respond_service_unavailable_when_circuit_is_open() {
    var response =
        fallback.unavailable(
            requestWith(
                CallNotPermittedException.createCallNotPermittedException(
                    CircuitBreaker.ofDefaults("ordering"))));

    assertThat(response.getStatusCode()).isEqualTo(HttpStatus.SERVICE_UNAVAILABLE);
    assertThat(response.getHeaders().getFirst("Retry-After")).isEqualTo("10");
    assertThat(response.getBody().getType().toString()).endsWith("/service-unavailable");
  }

  @Test
  @DisplayName("Sin excepción en el forward nunca responde 200")
  void should_respond_service_unavailable_when_no_failure_is_forwarded() {
    var response = fallback.unavailable(new MockHttpServletRequest("GET", "/fallback/unavailable"));

    assertThat(response.getStatusCode()).isEqualTo(HttpStatus.SERVICE_UNAVAILABLE);
    assertThat(response.getHeaders().getFirst("Retry-After")).isEqualTo("1");
  }

  @Test
  @DisplayName("Retry-After se redondea hacia arriba con mínimo 1 segundo")
  void should_round_up_retry_after_when_wait_is_not_a_whole_number_of_seconds() {
    assertThat(GatewayFallbackController.retryAfterSeconds(Duration.ofMillis(100))).isEqualTo(1);
    assertThat(GatewayFallbackController.retryAfterSeconds(Duration.ofSeconds(10))).isEqualTo(10);
    assertThat(GatewayFallbackController.retryAfterSeconds(Duration.ofMillis(1001))).isEqualTo(2);
  }

  private static MockHttpServletRequest requestWith(Throwable failure) {
    var request = new MockHttpServletRequest("GET", "/api/orders");
    request.setAttribute(CIRCUITBREAKER_EXECUTION_EXCEPTION_ATTR, failure);
    return request;
  }
}
