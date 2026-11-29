package com.codeja.master_acdc.ordering;

import static com.github.tomakehurst.wiremock.client.WireMock.aResponse;
import static com.github.tomakehurst.wiremock.client.WireMock.equalTo;
import static com.github.tomakehurst.wiremock.client.WireMock.equalToJson;
import static com.github.tomakehurst.wiremock.client.WireMock.post;
import static com.github.tomakehurst.wiremock.client.WireMock.postRequestedFor;
import static com.github.tomakehurst.wiremock.client.WireMock.urlEqualTo;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.codeja.master_acdc.IntegrationTest;
import com.codeja.master_acdc.OrderBearer;
import com.codeja.master_acdc.identity.domain.port.AccessTokenIssuer;
import com.codeja.master_acdc.ordering.domain.exception.PaymentTimeoutException;
import com.codeja.master_acdc.ordering.domain.exception.PaymentUnavailableException;
import com.codeja.master_acdc.ordering.domain.model.PaymentAttempt;
import com.codeja.master_acdc.ordering.domain.model.PaymentResult;
import com.codeja.master_acdc.ordering.domain.port.PaymentGateway;
import com.github.tomakehurst.wiremock.http.Fault;
import java.math.BigDecimal;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.oauth2.jwt.JwtDecoder;
import org.springframework.security.oauth2.server.resource.authentication.JwtAuthenticationToken;

@ExtendWith(OutputCaptureExtension.class)
class PaymentsAdapterIT extends IntegrationTest {
  @Autowired private PaymentGateway gateway;
  @Autowired private JdbcTemplate jdbc;
  @Autowired private AccessTokenIssuer issuer;
  @Autowired private JwtDecoder decoder;
  private String bearer;

  @BeforeEach
  void authenticate() {
    bearer = OrderBearer.issue(jdbc, issuer, UUID.randomUUID(), "CUSTOMER");
    SecurityContextHolder.getContext()
        .setAuthentication(new JwtAuthenticationToken(decoder.decode(bearer), List.of()));
  }

  @AfterEach
  void clearAuthentication() {
    SecurityContextHolder.clearContext();
  }

  @Test
  @DisplayName("La autorización envía importe, moneda y clave del intento")
  void should_forward_request_when_authorizing() {
    UUID id = UUID.randomUUID();
    stub(200, "{\"status\":\"AUTHORIZED\"}");
    assertThat(gateway.authorize(id, new PaymentAttempt(new BigDecimal("123.45"), 2)))
        .isEqualTo(PaymentResult.AUTHORIZED);
    wiremock()
        .verifyThat(
            1,
            postRequestedFor(urlEqualTo("/authorizations"))
                .withHeader("Idempotency-Key", equalTo("order-" + id + "-2"))
                .withHeader("Authorization", equalTo("Bearer " + bearer))
                .withRequestBody(equalToJson("{\"amount\":123.45,\"currency\":\"COP\"}")));
  }

  @Test
  @DisplayName("Los rechazos conservan el resultado y registran solo datos seguros")
  void should_decline_when_gateway_returns_declines(CapturedOutput output) {
    stub(200, "{\"status\":\"DECLINED\"}");
    assertThat(authorize()).isEqualTo(PaymentResult.DECLINED);
    for (int status : new int[] {402, 409}) {
      wiremock().resetRequests();
      String type = status == 402 ? "payment-declined" : "idempotency-conflict";
      stub(
          status,
          "{\"type\":\"https://api.master-acdc.dev/problems/"
              + type
              + "\","
              + "\"detail\":\"private-detail-marker\"}");
      assertThat(authorize()).isEqualTo(PaymentResult.DECLINED);
      wiremock().verifyThat(1, postRequestedFor(urlEqualTo("/authorizations")));
      assertThat(output).contains("HTTP " + status, "https://api.master-acdc.dev/problems/" + type);
      assertThat(output).doesNotContain("private-detail-marker", "private-header-marker", bearer);
    }
    stub(402, "{\"detail\":\"missing-type-private-marker\"}");
    assertThat(authorize()).isEqualTo(PaymentResult.DECLINED);
    assertThat(output).contains("HTTP 402").doesNotContain("missing-type-private-marker");
  }

  @Test
  @DisplayName("Los fallos de pasarela se traducen sin reintentos")
  void should_report_unavailable_when_gateway_fails() {
    stub(500, "{}");
    assertThatThrownBy(this::authorize).isInstanceOf(PaymentUnavailableException.class);
    wiremock().verifyThat(1, postRequestedFor(urlEqualTo("/authorizations")));
    wiremock().resetRequests();
    wiremock()
        .register(
            post(urlEqualTo("/authorizations"))
                .atPriority(1)
                .willReturn(aResponse().withFault(Fault.CONNECTION_RESET_BY_PEER)));
    assertThatThrownBy(this::authorize).isInstanceOf(PaymentUnavailableException.class);
    wiremock().verifyThat(1, postRequestedFor(urlEqualTo("/authorizations")));
  }

  @Test
  @DisplayName("Un timeout se traduce sin reintentar")
  void should_report_timeout_when_gateway_delays() {
    wiremock()
        .register(
            post(urlEqualTo("/authorizations"))
                .willReturn(aResponse().withFixedDelay(3000).withStatus(200)));
    assertThatThrownBy(this::authorize).isInstanceOf(PaymentTimeoutException.class);
    wiremock().verifyThat(1, postRequestedFor(urlEqualTo("/authorizations")));
  }

  @Test
  @DisplayName("Una respuesta sin estado es indisponibilidad")
  void should_report_unavailable_when_status_is_missing() {
    stub(200, "{}");
    assertThatThrownBy(this::authorize).isInstanceOf(PaymentUnavailableException.class);
  }

  private PaymentResult authorize() {
    return gateway.authorize(UUID.randomUUID(), new PaymentAttempt(BigDecimal.ONE, 0));
  }

  private void stub(int status, String body) {
    wiremock()
        .register(
            post(urlEqualTo("/authorizations"))
                .atPriority(1)
                .willReturn(
                    aResponse()
                        .withStatus(status)
                        .withHeader("Content-Type", "application/json")
                        .withHeader("X-Test-Private", "private-header-marker")
                        .withBody(body)));
  }
}
