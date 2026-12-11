package com.codeja.master_acdc.payments;

import static com.github.tomakehurst.wiremock.client.WireMock.aResponse;
import static com.github.tomakehurst.wiremock.client.WireMock.post;
import static com.github.tomakehurst.wiremock.client.WireMock.urlEqualTo;
import static org.assertj.core.api.Assertions.assertThat;

import com.codeja.master_acdc.IntegrationTest;
import com.codeja.master_acdc.payments.domain.model.CaptureOutcome;
import com.codeja.master_acdc.payments.domain.port.PaymentGateway;
import io.github.resilience4j.circuitbreaker.CircuitBreakerRegistry;
import java.math.BigDecimal;
import java.time.Duration;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;

/** El read-timeout del grupo de Boot corta la llamada antes de que WireMock responda. */
class PaymentGatewayTimeoutIT extends IntegrationTest {
  private static final UUID SAGA = UUID.fromString("713be12a-bf25-40d8-9297-309c3f670932");

  @Autowired private PaymentGateway gateway;
  @Autowired private CircuitBreakerRegistry circuitBreakers;

  @BeforeEach
  void reset_circuit() {
    circuitBreakers.circuitBreaker("paymentGateway").reset();
  }

  @Test
  @DisplayName("El read-timeout del grupo devuelve CAPTURED_NO_RESPONSE al vencer")
  void should_report_captured_without_response_when_gateway_exceeds_read_timeout() {
    wiremock()
        .register(
            post(urlEqualTo("/payments"))
                .willReturn(aResponse().withStatus(200).withFixedDelay(6000)));

    long started = System.nanoTime();
    CaptureOutcome outcome = gateway.capture(SAGA, new BigDecimal("10.00"), "COP");
    Duration elapsed = Duration.ofNanos(System.nanoTime() - started);

    assertThat(outcome).isEqualTo(CaptureOutcome.CAPTURED_NO_RESPONSE);
    assertThat(elapsed).isLessThan(Duration.ofSeconds(10));
  }
}
