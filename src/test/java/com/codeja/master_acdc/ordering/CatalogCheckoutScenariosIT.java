package com.codeja.master_acdc.ordering;

import static com.github.tomakehurst.wiremock.client.WireMock.aResponse;
import static com.github.tomakehurst.wiremock.client.WireMock.get;
import static com.github.tomakehurst.wiremock.client.WireMock.postRequestedFor;
import static com.github.tomakehurst.wiremock.client.WireMock.urlEqualTo;
import static com.github.tomakehurst.wiremock.client.WireMock.urlPathEqualTo;
import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.codeja.master_acdc.IntegrationTest;
import com.codeja.master_acdc.OrderBearer;
import com.codeja.master_acdc.identity.domain.port.AccessTokenIssuer;
import com.github.tomakehurst.wiremock.client.ResponseDefinitionBuilder;
import com.github.tomakehurst.wiremock.http.Fault;
import io.github.resilience4j.circuitbreaker.CircuitBreakerRegistry;
import java.math.BigDecimal;
import java.time.Duration;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.web.servlet.MockMvc;

class CatalogCheckoutScenariosIT extends IntegrationTest {
  @Autowired private MockMvc mvc;
  @Autowired private JdbcTemplate jdbc;
  @Autowired private AccessTokenIssuer issuer;
  @Autowired private CircuitBreakerRegistry breakers;
  private final UUID order = UUID.randomUUID();
  private final UUID product = UUID.randomUUID();
  private String bearer;

  @BeforeEach
  void prepareOrder() {
    UUID customer = UUID.randomUUID();
    bearer = OrderBearer.issue(jdbc, issuer, customer, "CUSTOMER");
    jdbc.update(
        "insert into orders (id, customer_id, status) values (?, ?, 'PENDING')", order, customer);
    jdbc.update(
        "insert into order_lines (order_id, product_id, quantity) values (?, ?, 2)",
        order,
        product);
    jdbc.update("insert into stock (product_id, available) values (?, 8)", product);
  }

  @Test
  @DisplayName("Precios disponibles permiten crear la compra")
  void should_accept_checkout_when_prices_are_available() throws Exception {
    stub(
        aResponse()
            .withStatus(200)
            .withHeader("Content-Type", "application/json")
            .withBody("[{\"id\":\"" + product + "\",\"sku\":\"SKU\",\"amount\":100}]"));
    var response =
        create()
            .andExpect(status().isAccepted())
            .andExpect(jsonPath("$.status").value("PENDING"))
            .andReturn()
            .getResponse();
    UUID created =
        UUID.fromString(
            tools.jackson.databind.json.JsonMapper.builder()
                .build()
                .readTree(response.getContentAsString())
                .path("id")
                .asText());
    assertThat(response.getHeader("Location")).isEqualTo("/api/orders/" + created);
    assertThat(response.getHeader("ETag")).isEqualTo("\"1\"");
    assertThat(
            jdbc.queryForObject(
                "select total from checkout_saga where order_id = ?", BigDecimal.class, created))
        .isEqualByComparingTo("200");
    assertStock();
    wiremock().verifyThat(0, postRequestedFor(urlEqualTo("/authorizations")));
  }

  @Test
  @DisplayName("Producto desconocido comunicado por catálogo")
  void should_reject_when_catalog_reports_unknown_product() throws Exception {
    stub(
        aResponse()
            .withStatus(404)
            .withHeader("Content-Type", "application/problem+json")
            .withBody("{\"type\":\"https://api.master-acdc.dev/problems/product-not-found\"}"));
    create()
        .andExpect(status().isUnprocessableEntity())
        .andExpect(
            jsonPath("$.type")
                .value("https://api.master-acdc.dev/problems/payment-price-unavailable"))
        .andExpect(header().doesNotExist("Retry-After"));
    assertUnchanged();
  }

  @Test
  @DisplayName("Error de servidor de Catálogo no crea pedido ni SAGA")
  void should_preserve_existing_orders_when_catalog_returns_server_error() throws Exception {
    for (int code : new int[] {500, 503}) {
      // Cada código se prueba como un fallo suelto con el circuito cerrado: con el circuito de
      // test, el primero pudo abrirlo.
      breakers.circuitBreaker("catalog").reset();
      stub(aResponse().withStatus(code));
      assertUnavailable();
    }
  }

  @Test
  @DisplayName("Retraso de catálogo se corta antes de dos segundos y medio")
  void should_time_out_when_catalog_is_slow() throws Exception {
    stub(aResponse().withStatus(200).withFixedDelay(3000));
    long start = System.nanoTime();
    assertUnavailable();
    assertThat(Duration.ofNanos(System.nanoTime() - start)).isLessThan(Duration.ofMillis(2500));
  }

  @Test
  @DisplayName("Conexión reiniciada de Catálogo no crea pedido ni SAGA")
  void should_preserve_existing_orders_when_catalog_resets_connection() throws Exception {
    stub(aResponse().withFault(Fault.CONNECTION_RESET_BY_PEER));
    assertUnavailable();
  }

  private void stub(ResponseDefinitionBuilder response) {
    wiremock()
        .register(
            get(urlPathEqualTo("/internal/catalog/prices")).atPriority(1).willReturn(response));
  }

  private org.springframework.test.web.servlet.ResultActions create() throws Exception {
    return mvc.perform(
        post("/api/orders")
            .header("Authorization", "Bearer " + bearer)
            .contentType("application/json")
            .content(
                """
                {"lines":[{"productId":"%s","quantity":2}]}
                """
                    .formatted(product)));
  }

  private void assertUnavailable() throws Exception {
    create()
        .andExpect(status().isServiceUnavailable())
        .andExpect(
            jsonPath("$.type").value("https://api.master-acdc.dev/problems/catalog-unavailable"))
        .andExpect(header().string("Retry-After", "1"));
    assertUnchanged();
  }

  private void assertUnchanged() {
    assertThat(jdbc.queryForObject("select count(*) from orders", Integer.class)).isEqualTo(1);
    assertThat(jdbc.queryForObject("select count(*) from checkout_saga", Integer.class)).isZero();
    assertThat(jdbc.queryForObject("select count(*) from checkout_command_outbox", Integer.class))
        .isZero();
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
    assertStock();
    wiremock().verifyThat(0, postRequestedFor(urlEqualTo("/authorizations")));
  }

  @Test
  @DisplayName("Producto omitido conserva el rechazo de precio existente")
  void should_reject_creation_when_price_response_omits_product() throws Exception {
    stub(aResponse().withStatus(200).withHeader("Content-Type", "application/json").withBody("[]"));
    create()
        .andExpect(status().isUnprocessableEntity())
        .andExpect(
            jsonPath("$.type")
                .value("https://api.master-acdc.dev/problems/payment-price-unavailable"));
    assertUnchanged();
  }

  @org.junit.jupiter.params.ParameterizedTest
  @org.junit.jupiter.params.provider.CsvSource({
    "400, unknown",
    "403, unknown",
    "404, unknown",
    "404, missing",
    "404, invalid"
  })
  @DisplayName("Error de cliente inesperado no es indisponibilidad")
  void should_preserve_internal_error_when_catalog_rejects_unexpectedly(int code, String type)
      throws Exception {
    String body =
        switch (type) {
          case "missing" -> "{}";
          case "invalid" -> "not-json";
          default -> "{\"type\":\"" + type + "\"}";
        };
    stub(
        aResponse()
            .withStatus(code)
            .withHeader("Content-Type", "application/problem+json")
            .withBody(body));
    create()
        .andExpect(status().isInternalServerError())
        .andExpect(
            jsonPath("$.type").value("https://api.master-acdc.dev/problems/catalog-call-failed"))
        .andExpect(header().doesNotExist("Retry-After"));
    assertUnchanged();
  }

  private void assertStock() {
    assertThat(
            jdbc.queryForObject(
                "select available from stock where product_id = ?", Integer.class, product))
        .isEqualTo(8);
  }
}
