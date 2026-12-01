package com.codeja.master_acdc.ordering;

import static com.github.tomakehurst.wiremock.client.WireMock.aResponse;
import static com.github.tomakehurst.wiremock.client.WireMock.get;
import static com.github.tomakehurst.wiremock.client.WireMock.postRequestedFor;
import static com.github.tomakehurst.wiremock.client.WireMock.urlEqualTo;
import static com.github.tomakehurst.wiremock.client.WireMock.urlPathEqualTo;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.codeja.master_acdc.IntegrationTest;
import com.codeja.master_acdc.OrderBearer;
import com.codeja.master_acdc.identity.domain.port.AccessTokenIssuer;
import com.codeja.master_acdc.ordering.domain.exception.CatalogCallFailedException;
import com.codeja.master_acdc.ordering.domain.exception.CatalogUnavailableException;
import com.codeja.master_acdc.ordering.domain.exception.PaymentPriceUnavailableException;
import com.codeja.master_acdc.ordering.domain.model.OrderLine;
import com.codeja.master_acdc.ordering.domain.port.OrderAmountCalculator;
import com.github.tomakehurst.wiremock.http.Fault;
import java.math.BigDecimal;
import java.time.Duration;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.AfterEach;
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
import org.springframework.test.web.servlet.MockMvc;

@ExtendWith(OutputCaptureExtension.class)
class CatalogOrderAmountCalculatorIT extends IntegrationTest {
  @Autowired private MockMvc mvc;
  @Autowired private JdbcTemplate jdbc;
  @Autowired private AccessTokenIssuer issuer;
  @Autowired private JwtDecoder decoder;
  @Autowired private OrderAmountCalculator calculator;

  @AfterEach
  void clearAuthentication() {
    SecurityContextHolder.clearContext();
  }

  @Test
  @DisplayName("El adaptador traduce respuestas de catálogo por estado y tipo")
  void should_classify_catalog_errors_when_http_responses_vary() {
    UUID product = authenticatedProduct();
    stubResponse(200, "[{\"id\":\"" + product + "\",\"sku\":\"SKU\",\"amount\":100}]");
    assertThat(calculator.calculate(List.of(new OrderLine(product, 2))))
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
      stubResponse(code, "{}");
      assertCalculationFails(product, CatalogUnavailableException.class);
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

  @Test
  @DisplayName("Error de cliente de catálogo produce fallo de integración")
  void should_return_internal_error_when_catalog_rejects_request() throws Exception {
    UUID order = UUID.randomUUID();
    UUID customer = UUID.randomUUID();
    UUID product = UUID.randomUUID();
    String bearer = OrderBearer.issue(jdbc, issuer, customer, "CUSTOMER");
    jdbc.update(
        "insert into orders (id, customer_id, status) values (?, ?, 'PENDING')", order, customer);
    jdbc.update(
        "insert into order_lines (order_id, product_id, quantity) values (?, ?, 2)",
        order,
        product);
    jdbc.update("insert into stock (product_id, available) values (?, 8)", product);
    stubResponse(403, "{}");
    mvc.perform(
            post("/api/orders/{id}/confirmation", order)
                .header("Authorization", "Bearer " + bearer))
        .andExpect(status().isInternalServerError())
        .andExpect(
            jsonPath("$.type").value("https://api.master-acdc.dev/problems/catalog-call-failed"))
        .andExpect(
            org.springframework.test.web.servlet.result.MockMvcResultMatchers.header()
                .doesNotExist("Retry-After"));
    assertUnchanged(order, product);
    wiremock().verifyThat(0, postRequestedFor(urlEqualTo("/authorizations")));
  }

  @Test
  @DisplayName("Error de cliente inesperado no es indisponibilidad")
  void should_log_safely_when_catalog_rejects_request(CapturedOutput output) {
    UUID product = authenticatedProduct();
    for (String detail : List.of("private-marker-one", "private-marker-two")) {
      stubResponse(403, "{\"detail\":\"" + detail + "\"}");
      assertCalculationFails(product, CatalogCallFailedException.class);
    }
    assertThat(output).contains("Catalog prices request failed: HTTP 403");
    assertThat(output).doesNotContain("private-marker-one", "private-marker-two");
  }

  @Test
  @DisplayName("Producto omitido conserva el rechazo de precio existente")
  void should_keep_order_unchanged_when_catalog_omits_product() throws Exception {
    UUID order = UUID.randomUUID();
    UUID customer = UUID.randomUUID();
    UUID product = UUID.randomUUID();
    String bearer = OrderBearer.issue(jdbc, issuer, customer, "CUSTOMER");
    jdbc.update(
        "insert into orders (id, customer_id, status) values (?, ?, 'PENDING')", order, customer);
    jdbc.update(
        "insert into order_lines (order_id, product_id, quantity) values (?, ?, 2)",
        order,
        product);
    jdbc.update("insert into stock (product_id, available) values (?, 8)", product);
    wiremock()
        .register(
            get(urlPathEqualTo("/internal/catalog/prices"))
                .willReturn(
                    aResponse()
                        .withStatus(200)
                        .withHeader("Content-Type", "application/json")
                        .withBody("[]")));

    mvc.perform(
            post("/api/orders/{id}/confirmation", order)
                .header("Authorization", "Bearer " + bearer))
        .andExpect(status().isUnprocessableEntity())
        .andExpect(
            jsonPath("$.type")
                .value("https://api.master-acdc.dev/problems/payment-price-unavailable"));
    assertUnchanged(order, product);
    wiremock().verifyThat(0, postRequestedFor(urlEqualTo("/authorizations")));
  }

  private void assertUnchanged(UUID order, UUID product) {
    assertThat(jdbc.queryForObject("select status from orders where id = ?", String.class, order))
        .isEqualTo("PENDING");
    assertThat(
            jdbc.queryForObject(
                "select payment_attempt from orders where id = ?", Integer.class, order))
        .isZero();
    assertThat(
            jdbc.queryForObject(
                "select payment_amount from orders where id = ?", BigDecimal.class, order))
        .isNull();
    assertThat(
            jdbc.queryForObject(
                "select available from stock where product_id = ?", Integer.class, product))
        .isEqualTo(8);
  }
}
