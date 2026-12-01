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
import java.math.BigDecimal;
import java.time.Duration;
import java.util.UUID;
import org.junit.jupiter.api.AfterEach;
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
  private final UUID order = UUID.randomUUID();
  private final UUID product = UUID.randomUUID();
  private String bearer;

  @AfterEach
  void cleanFixtures() {
    jdbc.update("delete from order_confirmation_outbox where order_id = ?", order);
    jdbc.update("delete from order_lines where order_id = ?", order);
    jdbc.update("delete from orders where id = ?", order);
    jdbc.update("delete from stock where product_id = ?", product);
  }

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
  @DisplayName("Precios disponibles permiten confirmar")
  void should_confirm_when_prices_are_available() throws Exception {
    stub(
        aResponse()
            .withStatus(200)
            .withHeader("Content-Type", "application/json")
            .withBody("[{\"id\":\"" + product + "\",\"sku\":\"SKU\",\"amount\":100}]"));
    wiremock()
        .register(
            com.github.tomakehurst.wiremock.client.WireMock.post(urlEqualTo("/authorizations"))
                .willReturn(
                    aResponse()
                        .withStatus(200)
                        .withHeader("Content-Type", "application/json")
                        .withBody("{\"status\":\"AUTHORIZED\"}")));
    confirm().andExpect(status().isOk()).andExpect(jsonPath("$.status").value("PAID"));
    assertThat(
            jdbc.queryForObject(
                "select payment_amount from orders where id = ?", BigDecimal.class, order))
        .isEqualByComparingTo("200");
    assertStock();
    wiremock().verifyThat(1, postRequestedFor(urlEqualTo("/authorizations")));
  }

  @Test
  @DisplayName("Producto desconocido comunicado por catálogo")
  void should_reject_when_catalog_reports_unknown_product() throws Exception {
    stub(
        aResponse()
            .withStatus(404)
            .withHeader("Content-Type", "application/problem+json")
            .withBody("{\"type\":\"https://api.master-acdc.dev/problems/product-not-found\"}"));
    confirm()
        .andExpect(status().isUnprocessableEntity())
        .andExpect(
            jsonPath("$.type")
                .value("https://api.master-acdc.dev/problems/payment-price-unavailable"))
        .andExpect(header().doesNotExist("Retry-After"));
    assertUnchanged();
  }

  @Test
  @DisplayName("Error de servidor del catálogo conserva reserva")
  void should_keep_reservation_when_catalog_returns_server_error() throws Exception {
    for (int code : new int[] {500, 503}) {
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
  @DisplayName("Conexión reiniciada de catálogo conserva reserva")
  void should_keep_reservation_when_catalog_resets_connection() throws Exception {
    stub(aResponse().withFault(Fault.CONNECTION_RESET_BY_PEER));
    assertUnavailable();
  }

  private void stub(ResponseDefinitionBuilder response) {
    wiremock()
        .register(
            get(urlPathEqualTo("/internal/catalog/prices")).atPriority(1).willReturn(response));
  }

  private org.springframework.test.web.servlet.ResultActions confirm() throws Exception {
    return mvc.perform(
        post("/api/orders/{id}/confirmation", order).header("Authorization", "Bearer " + bearer));
  }

  private void assertUnavailable() throws Exception {
    confirm()
        .andExpect(status().isServiceUnavailable())
        .andExpect(
            jsonPath("$.type").value("https://api.master-acdc.dev/problems/catalog-unavailable"))
        .andExpect(header().string("Retry-After", "1"));
    assertUnchanged();
  }

  private void assertUnchanged() {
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

  private void assertStock() {
    assertThat(
            jdbc.queryForObject(
                "select available from stock where product_id = ?", Integer.class, product))
        .isEqualTo(8);
  }
}
