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
import java.math.BigDecimal;
import java.util.UUID;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.web.servlet.MockMvc;

class CatalogOutageOrdersIT extends IntegrationTest {
  @Autowired private JdbcTemplate jdbc;
  @Autowired private MockMvc mvc;
  @Autowired private AccessTokenIssuer issuer;
  private final UUID customer = UUID.randomUUID();
  private final UUID product = UUID.randomUUID();
  private final UUID foreign = UUID.randomUUID();
  private String bearer;

  @BeforeEach
  void prepare() {
    bearer = OrderBearer.issue(jdbc, issuer, customer, "CUSTOMER");
    jdbc.update("insert into stock (product_id, available) values (?, 10)", product);
    stubPrices(503, "{}");
  }

  @AfterEach
  void cleanFixtures() {
    jdbc.update(
        """
        delete from order_confirmation_outbox
        where order_id in (select id from orders where customer_id = ?)
        """,
        customer);
    jdbc.update(
        """
        delete from order_lines where order_id in (select id from orders where customer_id = ?)
        """,
        customer);
    jdbc.update("delete from orders where customer_id = ?", customer);
    jdbc.update("delete from orders where id = ?", foreign);
    jdbc.update("delete from stock where product_id = ?", product);
  }

  @Test
  @DisplayName("Crear pedido con catálogo caído")
  void should_create_and_reserve_when_catalog_is_down() throws Exception {
    UUID order = createOrder();
    assertThat(order).isNotNull();
    assertStock();
    wiremock()
        .verifyThat(
            0,
            com.github.tomakehurst.wiremock.client.WireMock.getRequestedFor(
                urlPathEqualTo("/internal/catalog/prices")));
  }

  @Test
  @DisplayName("Consultar pedidos con catálogo caído")
  void should_read_only_owned_orders_when_catalog_is_down() throws Exception {
    UUID order = createOrder();
    UUID otherCustomer = UUID.randomUUID();
    OrderBearer.issue(jdbc, issuer, otherCustomer, "CUSTOMER");
    jdbc.update(
        "insert into orders (id, customer_id, status) values (?, ?, 'PENDING')",
        foreign,
        otherCustomer);
    projectFixtureOrders(java.util.Map.of());
    wiremock().resetRequests();
    mvc.perform(
            org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get(
                    "/api/orders/{id}", order)
                .header("Authorization", "Bearer " + bearer))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.id").value(order.toString()))
        .andExpect(jsonPath("$.customerId").doesNotExist())
        .andExpect(jsonPath("$.catalogAvailable").value(false))
        .andExpect(jsonPath("$.lines[0].productName").value(org.hamcrest.Matchers.nullValue()));
    mvc.perform(
            org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get("/api/orders")
                .param("status", "PENDING")
                .header("Authorization", "Bearer " + bearer))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.length()").value(1))
        .andExpect(jsonPath("$[0].id").value(order.toString()));
    wiremock()
        .verifyThat(
            0,
            com.github.tomakehurst.wiremock.client.WireMock.getRequestedFor(
                urlPathEqualTo("/internal/catalog/products")));
    assertStock();
  }

  @Test
  @DisplayName("Catálogo caído se recupera sin reiniciar pedidos")
  void should_confirm_without_reserving_again_when_catalog_recovers() throws Exception {
    UUID order = createOrder();
    confirm(order)
        .andExpect(status().isServiceUnavailable())
        .andExpect(header().string("Retry-After", "1"))
        .andExpect(
            jsonPath("$.type").value("https://api.master-acdc.dev/problems/catalog-unavailable"));
    assertThat(jdbc.queryForObject("select status from orders where id = ?", String.class, order))
        .isEqualTo("PENDING");
    assertThat(
            jdbc.queryForObject(
                "select payment_amount from orders where id = ?", BigDecimal.class, order))
        .isNull();
    assertThat(
            jdbc.queryForObject(
                "select payment_attempt from orders where id = ?", Integer.class, order))
        .isZero();
    assertStock();
    wiremock().verifyThat(0, postRequestedFor(urlEqualTo("/authorizations")));
    stubPrices(200, "[{\"id\":\"" + product + "\",\"sku\":\"SKU\",\"amount\":100}]");
    wiremock()
        .register(
            com.github.tomakehurst.wiremock.client.WireMock.post(urlEqualTo("/authorizations"))
                .willReturn(
                    aResponse()
                        .withStatus(200)
                        .withHeader("Content-Type", "application/json")
                        .withBody("{\"status\":\"AUTHORIZED\"}")));
    confirm(order).andExpect(status().isOk()).andExpect(jsonPath("$.status").value("PAID"));
    assertStock();
    wiremock().verifyThat(1, postRequestedFor(urlEqualTo("/authorizations")));
  }

  private UUID createOrder() throws Exception {
    mvc.perform(
            post("/api/orders")
                .header("Authorization", "Bearer " + bearer)
                .contentType(MediaType.APPLICATION_JSON)
                .content("{\"lines\":[{\"productId\":\"" + product + "\",\"quantity\":2}]}"))
        .andExpect(status().isCreated())
        .andExpect(jsonPath("$.status").value("PENDING"))
        .andExpect(jsonPath("$.customerId").doesNotExist());
    return jdbc.queryForObject("select id from orders where customer_id = ?", UUID.class, customer);
  }

  private org.springframework.test.web.servlet.ResultActions confirm(UUID order) throws Exception {
    return mvc.perform(
        post("/api/orders/{id}/confirmation", order).header("Authorization", "Bearer " + bearer));
  }

  private void stubPrices(int code, String body) {
    wiremock()
        .register(
            get(urlPathEqualTo("/internal/catalog/prices"))
                .atPriority(1)
                .willReturn(
                    aResponse()
                        .withStatus(code)
                        .withHeader("Content-Type", "application/json")
                        .withBody(body)));
  }

  private void assertStock() {
    assertThat(
            jdbc.queryForObject(
                "select available from stock where product_id = ?", Integer.class, product))
        .isEqualTo(8);
  }
}
