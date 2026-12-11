package com.codeja.master_acdc.ordering;

import static com.github.tomakehurst.wiremock.client.WireMock.aResponse;
import static com.github.tomakehurst.wiremock.client.WireMock.getRequestedFor;
import static com.github.tomakehurst.wiremock.client.WireMock.urlPathEqualTo;
import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.codeja.master_acdc.IntegrationTest;
import com.codeja.master_acdc.OrderBearer;
import com.codeja.master_acdc.identity.domain.port.AccessTokenIssuer;
import com.codeja.master_acdc.ordering.domain.model.OrderLine;
import com.codeja.master_acdc.ordering.domain.port.OrderAmountCalculator;
import com.github.tomakehurst.wiremock.client.ResponseDefinitionBuilder;
import com.github.tomakehurst.wiremock.http.Fault;
import io.github.resilience4j.circuitbreaker.CircuitBreakerRegistry;
import java.time.Duration;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.oauth2.jwt.JwtDecoder;
import org.springframework.security.oauth2.server.resource.authentication.JwtAuthenticationToken;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;
import tools.jackson.databind.json.JsonMapper;

class CatalogPricesFallbackIT extends IntegrationTest {
  private static final JsonMapper JSON = JsonMapper.builder().build();
  private static final String CATALOG = "catalog";

  @Autowired private JdbcTemplate jdbc;
  @Autowired private MockMvc mvc;
  @Autowired private AccessTokenIssuer issuer;
  @Autowired private JwtDecoder decoder;
  @Autowired private OrderAmountCalculator calculator;
  @Autowired private CircuitBreakerRegistry breakers;

  private final UUID customer = UUID.randomUUID();
  private final UUID product = UUID.randomUUID();
  private String bearer;

  @BeforeEach
  void prepare() {
    bearer = OrderBearer.issue(jdbc, issuer, customer, "CUSTOMER");
    jdbc.update("insert into stock (product_id, available) values (?, 10)", product);
  }

  @AfterEach
  void clearAuthentication() {
    SecurityContextHolder.clearContext();
  }

  @Test
  @DisplayName("Crear pedido con catálogo caído y último precio en cache")
  void should_create_order_with_last_known_price_when_catalog_is_down() throws Exception {
    seedKnownPrice(100);
    stubPrices(aResponse().withFault(Fault.CONNECTION_RESET_BY_PEER));

    var response =
        place()
            .andExpect(status().isAccepted())
            .andExpect(jsonPath("$.status").value("PENDING"))
            .andExpect(jsonPath("$.pricesFromCache").value(true))
            .andReturn()
            .getResponse();

    UUID id = UUID.fromString(JSON.readTree(response.getContentAsString()).path("id").asText());
    assertThat(response.getHeader("Location")).isEqualTo("/api/orders/" + id);
    assertThat(response.getHeader("ETag")).isEqualTo("\"1\"");
    assertThat(orders()).isEqualTo(1);
    assertThat(sagas()).isEqualTo(1);
    assertThat(available()).isEqualTo(10);
  }

  @Test
  @DisplayName("Crear pedido con catálogo caído")
  void should_reject_creation_when_catalog_is_down_and_there_is_no_known_price() throws Exception {
    stubPrices(aResponse().withStatus(503));

    place()
        .andExpect(status().isServiceUnavailable())
        .andExpect(
            jsonPath("$.type").value("https://api.master-acdc.dev/problems/catalog-unavailable"))
        .andExpect(header().string("Retry-After", "1"));

    assertThat(orders()).isZero();
    assertThat(sagas()).isZero();
    assertThat(available()).isEqualTo(10);
  }

  @Test
  @DisplayName("404 product-not-found repetido no usa el precio en cache")
  void should_not_use_known_price_when_catalog_reports_unknown_product() throws Exception {
    seedKnownPrice(100);
    stubPrices(
        aResponse()
            .withStatus(404)
            .withHeader("Content-Type", "application/problem+json")
            .withBody("{\"type\":\"https://api.master-acdc.dev/problems/product-not-found\"}"));

    for (int attempt = 0; attempt < 2; attempt++) {
      place()
          .andExpect(status().isUnprocessableEntity())
          .andExpect(
              jsonPath("$.type")
                  .value("https://api.master-acdc.dev/problems/payment-price-unavailable"));
    }
    assertThat(orders()).isZero();
    assertThat(available()).isEqualTo(10);
  }

  @Test
  @DisplayName("Otro 4xx repetido no usa el precio en cache")
  void should_not_use_known_price_when_catalog_rejects_unexpectedly() throws Exception {
    seedKnownPrice(100);
    stubPrices(
        aResponse()
            .withStatus(400)
            .withHeader("Content-Type", "application/problem+json")
            .withBody("{\"type\":\"other\"}"));

    for (int attempt = 0; attempt < 2; attempt++) {
      place()
          .andExpect(status().isInternalServerError())
          .andExpect(
              jsonPath("$.type").value("https://api.master-acdc.dev/problems/catalog-call-failed"));
    }
    assertThat(orders()).isZero();
    assertThat(available()).isEqualTo(10);
  }

  @Test
  @DisplayName("Circuito abierto crea con precio en cache sin esperar timeouts")
  void should_create_with_known_price_without_waiting_when_circuit_is_open() throws Exception {
    seedKnownPrice(100);
    stubPrices(aResponse().withStatus(200).withFixedDelay(3000));
    wiremock().resetRequests();
    // Forzado y no solo abierto: la ventana de espera del perfil de test es corta y la petición
    // HTTP no debe competir con el fin del plazo para no ser intermitente.
    breakers.circuitBreaker(CATALOG).transitionToForcedOpenState();

    long start = System.nanoTime();
    place().andExpect(status().isAccepted()).andExpect(jsonPath("$.pricesFromCache").value(true));

    assertThat(Duration.ofNanos(System.nanoTime() - start)).isLessThan(Duration.ofMillis(2500));
    assertThat(wiremock().find(getRequestedFor(urlPathEqualTo("/internal/catalog/prices"))))
        .isEmpty();
    assertThat(wiremock().find(getRequestedFor(urlPathEqualTo("/internal/catalog/products"))))
        .isEmpty();
    assertThat(available()).isEqualTo(10);
  }

  @Test
  @DisplayName("Circuito abierto informa Retry-After del tiempo de apertura")
  void should_report_open_circuit_wait_when_there_is_no_known_price() throws Exception {
    breakers.circuitBreaker(CATALOG).transitionToForcedOpenState();

    place()
        .andExpect(status().isServiceUnavailable())
        .andExpect(
            jsonPath("$.type").value("https://api.master-acdc.dev/problems/catalog-unavailable"))
        .andExpect(header().string("Retry-After", openWaitSeconds()));

    assertThat(orders()).isZero();
    assertThat(available()).isEqualTo(10);
  }

  private void seedKnownPrice(int amount) {
    SecurityContextHolder.getContext()
        .setAuthentication(new JwtAuthenticationToken(decoder.decode(bearer), List.of()));
    stubPrices(
        aResponse()
            .withStatus(200)
            .withHeader("Content-Type", "application/json")
            .withBody("[{\"id\":\"" + product + "\",\"sku\":\"SKU\",\"amount\":" + amount + "}]"));
    assertThat(calculator.calculate(List.of(new OrderLine(product, 1))).pricesFromCache())
        .isFalse();
    SecurityContextHolder.clearContext();
    wiremock().resetRequests();
  }

  private ResultActions place() throws Exception {
    return mvc.perform(
        post("/api/orders")
            .header("Authorization", "Bearer " + bearer)
            .contentType("application/json")
            .content("{\"lines\":[{\"productId\":\"" + product + "\",\"quantity\":2}]}"));
  }

  private void stubPrices(ResponseDefinitionBuilder response) {
    wiremock()
        .register(
            com.github.tomakehurst.wiremock.client.WireMock.get(
                    urlPathEqualTo("/internal/catalog/prices"))
                .atPriority(1)
                .willReturn(response));
  }

  private String openWaitSeconds() {
    long waitMillis =
        breakers
            .getConfiguration(CATALOG)
            .orElseGet(breakers::getDefaultConfig)
            .getWaitIntervalFunctionInOpenState()
            .apply(1);
    return Long.toString(Math.max(1, (long) Math.ceil(waitMillis / 1000.0)));
  }

  private int orders() {
    return jdbc.queryForObject("select count(*) from orders", Integer.class);
  }

  private int sagas() {
    return jdbc.queryForObject("select count(*) from checkout_saga", Integer.class);
  }

  private int available() {
    return jdbc.queryForObject(
        "select available from stock where product_id = ?", Integer.class, product);
  }
}
