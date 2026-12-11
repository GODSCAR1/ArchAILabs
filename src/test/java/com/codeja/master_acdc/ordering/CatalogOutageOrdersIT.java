package com.codeja.master_acdc.ordering;

import static com.github.tomakehurst.wiremock.client.WireMock.aResponse;
import static com.github.tomakehurst.wiremock.client.WireMock.getRequestedFor;
import static com.github.tomakehurst.wiremock.client.WireMock.postRequestedFor;
import static com.github.tomakehurst.wiremock.client.WireMock.urlEqualTo;
import static com.github.tomakehurst.wiremock.client.WireMock.urlPathEqualTo;
import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.codeja.master_acdc.IntegrationTest;
import com.codeja.master_acdc.OrderBearer;
import com.codeja.master_acdc.identity.domain.port.AccessTokenIssuer;
import io.github.resilience4j.circuitbreaker.CircuitBreakerRegistry;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.web.servlet.MockMvc;
import tools.jackson.databind.json.JsonMapper;

class CatalogOutageOrdersIT extends IntegrationTest {
  private static final JsonMapper JSON = JsonMapper.builder().build();

  @Autowired private JdbcTemplate jdbc;
  @Autowired private MockMvc mvc;
  @Autowired private AccessTokenIssuer issuer;
  @Autowired private CircuitBreakerRegistry breakers;
  private final UUID customer = UUID.randomUUID();
  private final UUID product = UUID.randomUUID();
  private String bearer;

  @BeforeEach
  void prepare() {
    bearer = OrderBearer.issue(jdbc, issuer, customer, "CUSTOMER");
    jdbc.update("insert into stock (product_id, available) values (?, 10)", product);
    stubPrices(503, "{}");
  }

  @Test
  @DisplayName("Crear pedido con catálogo caído")
  void should_reject_creation_when_catalog_is_down() throws Exception {
    place()
        .andExpect(status().isServiceUnavailable())
        .andExpect(header().string("Retry-After", "1"))
        .andExpect(
            jsonPath("$.type").value("https://api.master-acdc.dev/problems/catalog-unavailable"));

    assertThat(jdbc.queryForObject("select count(*) from orders", Integer.class)).isZero();
    assertThat(jdbc.queryForObject("select count(*) from checkout_saga", Integer.class)).isZero();
    assertThat(available()).isEqualTo(10);
    assertNoAuthorizations();
  }

  @Test
  @DisplayName("Consultar pedidos con catálogo caído")
  void should_read_only_owned_orders_when_catalog_is_down() throws Exception {
    UUID order = UUID.randomUUID();
    jdbc.update(
        "insert into orders (id, customer_id, status) values (?, ?, 'PENDING')", order, customer);
    jdbc.update(
        "insert into order_lines (order_id, product_id, quantity) values (?, ?, 2)",
        order,
        product);
    projectFixtureOrders(java.util.Map.of());
    wiremock().resetRequests();

    mvc.perform(get("/api/orders/{id}", order).header("Authorization", "Bearer " + bearer))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.id").value(order.toString()))
        .andExpect(jsonPath("$.customerId").doesNotExist())
        .andExpect(jsonPath("$.catalogAvailable").value(false))
        .andExpect(jsonPath("$.lines[0].productName").value(org.hamcrest.Matchers.nullValue()));
    mvc.perform(
            get("/api/orders")
                .param("status", "PENDING")
                .header("Authorization", "Bearer " + bearer))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.length()").value(1))
        .andExpect(jsonPath("$[0].id").value(order.toString()));

    wiremock().verifyThat(0, getRequestedFor(urlPathEqualTo("/internal/catalog/products")));
    wiremock().verifyThat(0, getRequestedFor(urlPathEqualTo("/internal/catalog/prices")));
    assertThat(available()).isEqualTo(10);
  }

  @Test
  @DisplayName("Catálogo caído se recupera sin reiniciar pedidos")
  void should_accept_after_recovery_when_catalog_was_down() throws Exception {
    place()
        .andExpect(status().isServiceUnavailable())
        .andExpect(
            jsonPath("$.type").value("https://api.master-acdc.dev/problems/catalog-unavailable"));
    assertThat(jdbc.queryForObject("select count(*) from orders", Integer.class)).isZero();
    assertThat(available()).isEqualTo(10);

    // El 503 anterior pudo abrir el circuito de test: la recuperación se prueba con el circuito
    // cerrado, que es el estado tras esperar waitDurationInOpenState.
    breakers.circuitBreaker("catalog").reset();
    stubPrices(200, "[{\"id\":\"" + product + "\",\"sku\":\"SKU\",\"amount\":100}]");
    var response = place().andExpect(status().isAccepted()).andReturn().getResponse();
    UUID id = UUID.fromString(JSON.readTree(response.getContentAsString()).path("id").asText());
    assertThat(response.getHeader("Location")).isEqualTo("/api/orders/" + id);
    assertThat(response.getHeader("ETag")).isEqualTo("\"1\"");
    assertThat(jdbc.queryForObject("select count(*) from orders", Integer.class)).isEqualTo(1);
    assertThat(jdbc.queryForObject("select count(*) from checkout_saga", Integer.class))
        .isEqualTo(1);
    assertThat(available()).isEqualTo(10);
    assertNoAuthorizations();
  }

  private org.springframework.test.web.servlet.ResultActions place() throws Exception {
    return mvc.perform(
        post("/api/orders")
            .header("Authorization", "Bearer " + bearer)
            .contentType(MediaType.APPLICATION_JSON)
            .content("{\"lines\":[{\"productId\":\"" + product + "\",\"quantity\":2}]}"));
  }

  private void stubPrices(int code, String body) {
    wiremock()
        .register(
            com.github.tomakehurst.wiremock.client.WireMock.get(
                    urlPathEqualTo("/internal/catalog/prices"))
                .atPriority(1)
                .willReturn(
                    aResponse()
                        .withStatus(code)
                        .withHeader("Content-Type", "application/json")
                        .withBody(body)));
  }

  private int available() {
    return jdbc.queryForObject(
        "select available from stock where product_id = ?", Integer.class, product);
  }

  private void assertNoAuthorizations() {
    wiremock().verifyThat(0, postRequestedFor(urlEqualTo("/authorizations")));
  }
}
