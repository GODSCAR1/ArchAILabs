package com.codeja.master_acdc.ordering;

import static com.github.tomakehurst.wiremock.client.WireMock.aResponse;
import static com.github.tomakehurst.wiremock.client.WireMock.getRequestedFor;
import static com.github.tomakehurst.wiremock.client.WireMock.postRequestedFor;
import static com.github.tomakehurst.wiremock.client.WireMock.urlEqualTo;
import static com.github.tomakehurst.wiremock.client.WireMock.urlPathEqualTo;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.codeja.master_acdc.IntegrationTest;
import com.codeja.master_acdc.OrderBearer;
import com.codeja.master_acdc.identity.domain.port.AccessTokenIssuer;
import com.codeja.master_acdc.ordering.infrastructure.adapters.out.catalog.CatalogClient;
import com.github.tomakehurst.wiremock.http.Fault;
import java.time.Duration;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;

@ExtendWith(OutputCaptureExtension.class)
class CheckoutPaymentIT extends IntegrationTest {
  private final UUID customer = UUID.randomUUID();
  private final UUID product = UUID.randomUUID();
  @Autowired private MockMvc mvc;
  @Autowired private JdbcTemplate jdbc;
  @Autowired private AccessTokenIssuer issuer;
  @Autowired private CatalogClient catalogClient;
  private String bearer;

  @BeforeEach
  void prepare_order() {
    bearer = OrderBearer.issue(jdbc, issuer, customer, "CUSTOMER");
    jdbc.update("insert into stock (product_id, available) values (?, 10)", product);
  }

  @Test
  @DisplayName("Catálogo falla al consultar precios")
  void should_not_create_checkout_when_catalog_fails() throws Exception {
    stubPrices(aResponse().withStatus(500));
    assertCatalogUnavailable();
  }

  @Test
  @DisplayName("Conexión reiniciada al consultar precios")
  void should_not_create_checkout_when_catalog_connection_resets() throws Exception {
    stubPrices(aResponse().withFault(Fault.CONNECTION_RESET_BY_PEER));
    assertCatalogUnavailable();
  }

  @Test
  @DisplayName("Catálogo tarda demasiado en responder")
  void should_not_create_checkout_when_catalog_times_out() throws Exception {
    stubPrices(aResponse().withFixedDelay(3000).withStatus(200));
    long start = System.nanoTime();
    assertCatalogUnavailable();
    assertThat(Duration.ofNanos(System.nanoTime() - start)).isLessThan(Duration.ofMillis(2500));
  }

  @Test
  @DisplayName("Falta precio en la respuesta del catálogo")
  void should_not_create_checkout_when_catalog_omits_price() throws Exception {
    stubPrices(validPrice("[]"));
    assertPriceUnavailable();
  }

  @Test
  @DisplayName("Precio ausente impide crear el pedido")
  void should_reject_creation_when_product_price_is_missing() throws Exception {
    stubPrices(validPrice("[]"));
    assertPriceUnavailable();
  }

  @Test
  @DisplayName("Consulta de precios exige JWT de usuario")
  void should_fail_when_catalog_is_called_without_user_jwt() {
    assertThatThrownBy(() -> catalogClient.prices(List.of(product)))
        .isInstanceOf(IllegalStateException.class);
    assertNoPriceLookup();
  }

  @Test
  @DisplayName("El detalle remoto no decide la traducción")
  void should_ignore_detail_when_catalog_reports_errors(CapturedOutput output) throws Exception {
    for (String detail : List.of("private-marker-one", "private-marker-two")) {
      catalogError(404, "https://api.master-acdc.dev/problems/product-not-found", detail);
      createCheckout()
          .andExpect(status().isUnprocessableEntity())
          .andExpect(
              jsonPath("$.type")
                  .value("https://api.master-acdc.dev/problems/payment-price-unavailable"));
      catalogError(403, "unknown", detail);
      createCheckout()
          .andExpect(status().isInternalServerError())
          .andExpect(
              jsonPath("$.type").value("https://api.master-acdc.dev/problems/catalog-call-failed"))
          .andExpect(header().doesNotExist("Retry-After"));
    }
    assertNoNewCheckout();
    assertThat(output).contains("Catalog prices request failed: HTTP 403");
    assertThat(output).doesNotContain("private-marker-one", "private-marker-two");
  }

  @Test
  @DisplayName("Listado de pedidos en pago")
  void should_list_only_owned_orders_when_filtering_paying() throws Exception {
    UUID order = UUID.randomUUID();
    jdbc.update(
        "insert into orders (id, customer_id, status) values (?, ?, 'PAYING')", order, customer);
    UUID otherCustomer = UUID.randomUUID();
    OrderBearer.issue(jdbc, issuer, otherCustomer, "CUSTOMER");
    jdbc.update(
        "insert into orders (id, customer_id, status) values (?, ?, 'PAYING')",
        UUID.randomUUID(),
        otherCustomer);
    projectFixtureOrders(java.util.Map.of());
    mvc.perform(
            get("/api/orders")
                .param("status", "PAYING")
                .header("Authorization", "Bearer " + bearer))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.length()").value(1))
        .andExpect(jsonPath("$[0].id").value(order.toString()));
    assertThat(
            jdbc.queryForObject(
                "select available from stock where product_id = ?", Integer.class, product))
        .isEqualTo(10);
  }

  private void assertCatalogUnavailable() throws Exception {
    createCheckout()
        .andExpect(status().isServiceUnavailable())
        .andExpect(header().string("Retry-After", "1"))
        .andExpect(
            jsonPath("$.type").value("https://api.master-acdc.dev/problems/catalog-unavailable"));
    assertNoNewCheckout();
  }

  private void assertPriceUnavailable() throws Exception {
    createCheckout()
        .andExpect(status().isUnprocessableEntity())
        .andExpect(
            jsonPath("$.type")
                .value("https://api.master-acdc.dev/problems/payment-price-unavailable"));
    assertNoNewCheckout();
  }

  private ResultActions createCheckout() throws Exception {
    return mvc.perform(
        post("/api/orders")
            .header("Authorization", "Bearer " + bearer)
            .contentType("application/json")
            .content("{\"lines\":[{\"productId\":\"" + product + "\",\"quantity\":2}]}"));
  }

  private void assertNoNewCheckout() {
    assertThat(jdbc.queryForObject("select count(*) from orders", Integer.class)).isZero();
    assertThat(jdbc.queryForObject("select count(*) from checkout_saga", Integer.class)).isZero();
    assertThat(jdbc.queryForObject("select count(*) from checkout_command_outbox", Integer.class))
        .isZero();
    assertThat(
            jdbc.queryForObject(
                "select available from stock where product_id = ?", Integer.class, product))
        .isEqualTo(10);
    assertNoAuthorizations();
  }

  private void stubPrices(
      com.github.tomakehurst.wiremock.client.ResponseDefinitionBuilder response) {
    wiremock()
        .register(
            com.github.tomakehurst.wiremock.client.WireMock.get(
                    urlPathEqualTo("/internal/catalog/prices"))
                .atPriority(1)
                .willReturn(response));
  }

  private com.github.tomakehurst.wiremock.client.ResponseDefinitionBuilder validPrice(String body) {
    return aResponse()
        .withStatus(200)
        .withHeader("Content-Type", "application/json")
        .withBody(body);
  }

  private void catalogError(int code, String type, String detail) {
    stubPrices(
        aResponse()
            .withStatus(code)
            .withHeader("Content-Type", "application/problem+json")
            .withBody("{\"type\":\"" + type + "\",\"detail\":\"" + detail + "\"}"));
  }

  private void assertNoPriceLookup() {
    wiremock().verifyThat(0, getRequestedFor(urlPathEqualTo("/internal/catalog/prices")));
  }

  private void assertNoAuthorizations() {
    wiremock().verifyThat(0, postRequestedFor(urlEqualTo("/authorizations")));
  }
}
