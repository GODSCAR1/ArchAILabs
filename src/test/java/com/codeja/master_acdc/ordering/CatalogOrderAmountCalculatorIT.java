package com.codeja.master_acdc.ordering;

import static com.github.tomakehurst.wiremock.client.WireMock.aResponse;
import static com.github.tomakehurst.wiremock.client.WireMock.get;
import static com.github.tomakehurst.wiremock.client.WireMock.urlPathEqualTo;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.codeja.master_acdc.IntegrationTest;
import com.codeja.master_acdc.OrderBearer;
import com.codeja.master_acdc.identity.domain.port.AccessTokenIssuer;
import com.codeja.master_acdc.ordering.domain.exception.CatalogCallFailedException;
import com.codeja.master_acdc.ordering.domain.exception.CatalogUnavailableException;
import com.codeja.master_acdc.ordering.domain.exception.PaymentPriceUnavailableException;
import com.codeja.master_acdc.ordering.domain.model.OrderLine;
import com.codeja.master_acdc.ordering.domain.port.OrderAmountCalculator;
import com.github.tomakehurst.wiremock.http.Fault;
import io.github.resilience4j.circuitbreaker.CircuitBreakerRegistry;
import java.time.Duration;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.oauth2.jwt.JwtDecoder;
import org.springframework.security.oauth2.server.resource.authentication.JwtAuthenticationToken;

@ExtendWith(OutputCaptureExtension.class)
class CatalogOrderAmountCalculatorIT extends IntegrationTest {
  @Autowired private JdbcTemplate jdbc;
  @Autowired private AccessTokenIssuer issuer;
  @Autowired private JwtDecoder decoder;
  @Autowired private OrderAmountCalculator calculator;
  @Autowired private CircuitBreakerRegistry breakers;

  @AfterEach
  void clearAuthentication() {
    SecurityContextHolder.clearContext();
  }

  @Test
  @DisplayName("El adaptador traduce respuestas de catálogo por estado y tipo")
  void should_classify_catalog_errors_when_http_responses_vary() {
    UUID product = authenticatedProduct();
    stubResponse(200, "[{\"id\":\"" + product + "\",\"sku\":\"SKU\",\"amount\":100}]");
    assertThat(calculator.calculate(List.of(new OrderLine(product, 2))).total())
        .isEqualByComparingTo("200");
    stubResponse(200, "[]");
    assertCalculationFails(product, PaymentPriceUnavailableException.class);
    stubResponse(404, "{\"type\":\"https://api.master-acdc.dev/problems/product-not-found\"}");
    assertCalculationFails(product, PaymentPriceUnavailableException.class);
    for (int code : List.of(400, 401, 403, 409, 422, 429)) {
      stubResponse(code, "{\"type\":\"other\"}");
      assertCalculationFails(product, CatalogCallFailedException.class);
    }
    for (String body : List.of("{\"type\":\"other\"}", "{}", "not-json")) {
      stubResponse(404, body);
      assertCalculationFails(product, CatalogCallFailedException.class);
    }
    for (int code : List.of(500, 503)) {
      // Un id nunca cotizado: el fallback no puede completar el importe con la cache del 200
      // previo.
      breakers.circuitBreaker("catalog").reset();
      stubResponse(code, "{}");
      assertCalculationFails(UUID.randomUUID(), CatalogUnavailableException.class);
    }
  }

  @Test
  @DisplayName("El adaptador limita demoras y traduce conexiones reiniciadas")
  void should_report_unavailability_when_catalog_transport_fails() {
    UUID product = authenticatedProduct();
    wiremock()
        .register(
            get(urlPathEqualTo("/internal/catalog/prices"))
                .atPriority(1)
                .willReturn(aResponse().withFault(Fault.CONNECTION_RESET_BY_PEER)));
    assertCalculationFails(product, CatalogUnavailableException.class);
    breakers.circuitBreaker("catalog").reset();
    wiremock()
        .register(
            get(urlPathEqualTo("/internal/catalog/prices"))
                .atPriority(1)
                .willReturn(aResponse().withStatus(200).withFixedDelay(3000)));
    long start = System.nanoTime();
    assertCalculationFails(product, CatalogUnavailableException.class);
    assertThat(Duration.ofNanos(System.nanoTime() - start)).isLessThan(Duration.ofMillis(2500));
  }

  private UUID authenticatedProduct() {
    String bearer = OrderBearer.issue(jdbc, issuer, UUID.randomUUID(), "CUSTOMER");
    SecurityContextHolder.getContext()
        .setAuthentication(new JwtAuthenticationToken(decoder.decode(bearer), List.of()));
    return UUID.randomUUID();
  }

  private void stubResponse(int status, String body) {
    wiremock()
        .register(
            get(urlPathEqualTo("/internal/catalog/prices"))
                .atPriority(1)
                .willReturn(
                    aResponse()
                        .withStatus(status)
                        .withHeader("Content-Type", "application/problem+json")
                        .withBody(body)));
  }

  private void assertCalculationFails(UUID product, Class<? extends RuntimeException> expected) {
    assertThatThrownBy(() -> calculator.calculate(List.of(new OrderLine(product, 2))))
        .isInstanceOf(expected);
  }
}
