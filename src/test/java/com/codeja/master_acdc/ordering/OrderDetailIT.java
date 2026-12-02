package com.codeja.master_acdc.ordering;

import static com.github.tomakehurst.wiremock.client.WireMock.aResponse;
import static com.github.tomakehurst.wiremock.client.WireMock.getRequestedFor;
import static com.github.tomakehurst.wiremock.client.WireMock.urlPathEqualTo;
import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.codeja.master_acdc.OrderBearer;
import com.codeja.master_acdc.identity.IdentityIntegrationSupport;
import com.codeja.master_acdc.identity.domain.port.AccessTokenIssuer;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.test.web.servlet.ResultActions;

class OrderDetailIT extends IdentityIntegrationSupport {
  @Autowired private MockMvc mvc;
  @Autowired private JdbcTemplate jdbc;
  @Autowired private AccessTokenIssuer issuer;
  @Autowired private com.codeja.master_acdc.identity.domain.port.SessionVersions sessionVersions;
  private UUID owner;
  private UUID order;
  private UUID product;

  @BeforeEach
  void seed_order_and_stock() {
    owner = UUID.randomUUID();
    order = UUID.randomUUID();
    product = UUID.randomUUID();
    jdbc.update("insert into orders(id,customer_id,status) values (?,?,'PENDING')", order, owner);
    jdbc.update(
        "insert into order_lines(order_id,product_id,quantity) values (?,?,3)", order, product);
    jdbc.update("insert into stock(product_id,available) values (?,7)", product);
  }

  @Test
  @DisplayName("Detalle conserva nombres aunque cambie Catálogo")
  void should_keep_captured_names_when_catalog_names_change() throws Exception {
    projectFixtureOrders(java.util.Map.of(product, "Actual"));
    stubCatalog(200, "[{\"id\":\"" + product + "\",\"sku\":\"SKU\",\"name\":\"Nuevo\"}]");
    detail(order.toString(), owner, "CUSTOMER")
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.catalogAvailable").value(true))
        .andExpect(jsonPath("$.lines[0].productName").value("Actual"));
    wiremock().verifyThat(0, getRequestedFor(urlPathEqualTo("/internal/catalog/products")));
    unchanged();
  }

  @Test
  @DisplayName("Captura parcial conserva los nombres disponibles")
  void should_keep_available_names_when_capture_is_partial() throws Exception {
    UUID missing = UUID.randomUUID();
    jdbc.update(
        "insert into order_lines(order_id,product_id,quantity) values (?,?,2)", order, missing);
    projectFixtureOrders(java.util.Map.of(product, "Capturado"));
    detail(order.toString(), owner, "CUSTOMER")
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.catalogAvailable").value(false))
        .andExpect(
            jsonPath("$.lines[?(@.productId == '" + product + "')].productName")
                .value(org.hamcrest.Matchers.contains("Capturado")))
        .andExpect(
            jsonPath("$.lines[?(@.productId == '" + missing + "')].productName")
                .value(org.hamcrest.Matchers.contains(org.hamcrest.Matchers.nullValue())));
    unchanged();
  }

  @Test
  @DisplayName("Caída actual de Catálogo no altera nombres capturados")
  void should_keep_snapshot_when_catalog_is_unavailable() throws Exception {
    projectFixtureOrders(java.util.Map.of(product, "Capturado"));
    stubCatalog(503, "{}");
    detail(order.toString(), owner, "CUSTOMER")
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.catalogAvailable").value(true))
        .andExpect(jsonPath("$.lines[0].productName").value("Capturado"));
    wiremock().verifyThat(0, getRequestedFor(urlPathEqualTo("/internal/catalog/products")));
    unchanged();
  }

  @Test
  @DisplayName("Pedido importado no inventa nombres de producto")
  void should_return_unknown_names_when_order_is_imported() throws Exception {
    projectFixtureOrders(java.util.Map.of());
    detail(order.toString(), owner, "CUSTOMER")
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.catalogAvailable").value(false))
        .andExpect(jsonPath("$.lines[0].productName").value(org.hamcrest.Matchers.nullValue()));
    unchanged();
  }

  @Test
  @DisplayName("Detalle ajeno sigue protegido")
  void should_not_call_catalog_when_order_belongs_to_another_customer() throws Exception {
    detail(order.toString(), UUID.randomUUID(), "CUSTOMER")
        .andExpect(status().isNotFound())
        .andExpect(
            jsonPath("$.type").value("https://api.master-acdc.dev/problems/order-not-found"));
    wiremock().verifyThat(0, getRequestedFor(urlPathEqualTo("/internal/catalog/products")));
    unchanged();
  }

  private void stubCatalog(int code, String body) {
    wiremock()
        .register(
            com.github.tomakehurst.wiremock.client.WireMock.get(
                    urlPathEqualTo("/internal/catalog/products"))
                .willReturn(
                    aResponse()
                        .withStatus(code)
                        .withHeader("Content-Type", "application/json")
                        .withBody(body)));
  }

  @Test
  @DisplayName("Detalle propio y lectura global")
  void should_read_own_or_global_order_when_account_has_read_permission() throws Exception {
    detail(order.toString(), owner, "CUSTOMER")
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.id").value(order.toString()))
        .andExpect(jsonPath("$.customerId").doesNotExist())
        .andExpect(jsonPath("$.lines[0].quantity").value(3));
    detail(order.toString(), null, "SUPPORT").andExpect(status().isOk());
    detail(order.toString(), null, "ADMIN").andExpect(status().isOk());
    unchanged();
  }

  @Test
  @DisplayName("Detalle ajeno o inexistente")
  void should_hide_missing_malformed_or_foreign_order_when_customer_reads_detail()
      throws Exception {
    for (String id : new String[] {order.toString(), UUID.randomUUID().toString(), "not-uuid"}) {
      MvcResult result = detail(id, UUID.randomUUID(), "CUSTOMER").andReturn();
      assertThat(result.getResponse().getStatus())
          .as("pedido ajeno, inexistente o mal formado (%s): 404 sin revelar si existe", id)
          .isEqualTo(404);
      jsonPath("$.type")
          .value("https://api.master-acdc.dev/problems/order-not-found")
          .match(result);
    }
    unchanged();
  }

  @Test
  @DisplayName("Ausencia de permiso de lectura oculta existencia")
  void should_reject_before_existence_checks_when_actor_has_no_read_permission() throws Exception {
    for (String id : new String[] {order.toString(), UUID.randomUUID().toString(), "not-uuid"}) {
      detail(id, owner, "CATALOG_MANAGER")
          .andExpect(status().isForbidden())
          .andExpect(jsonPath("$.type").value("https://api.master-acdc.dev/problems/forbidden"));
    }
    unchanged();
  }

  @Test
  @DisplayName("Cliente ausente no abre el alcance")
  void should_hide_detail_when_customer_account_is_unlinked() throws Exception {
    detail(order.toString(), null, "CUSTOMER").andExpect(status().isNotFound());
    unchanged();
  }

  @Test
  @DisplayName("Usuario multirrol no puede cancelar un pedido ajeno")
  void should_keep_cancellation_owned_when_actor_also_has_global_reading() throws Exception {
    projectFixtureOrders(java.util.Map.of());
    String token = OrderBearer.issue(jdbc, issuer, UUID.randomUUID(), "CUSTOMER", "SUPPORT");
    mvc.perform(get("/api/orders/{id}", order).header("Authorization", "Bearer " + token))
        .andExpect(status().isOk());
    mvc.perform(
            post("/api/orders/{id}/cancellation", order).header("Authorization", "Bearer " + token))
        .andExpect(status().isNotFound())
        .andExpect(
            jsonPath("$.type").value("https://api.master-acdc.dev/problems/order-not-found"));
    unchanged();
  }

  @Test
  void should_reject_missing_account_when_bearer_has_read_permission() throws Exception {
    String token = OrderBearer.issue(jdbc, issuer, null, "SUPPORT");
    sessionVersions.current(
        UUID.fromString(com.nimbusds.jwt.SignedJWT.parse(token).getJWTClaimsSet().getSubject()));
    UUID id =
        UUID.fromString(com.nimbusds.jwt.SignedJWT.parse(token).getJWTClaimsSet().getSubject());
    jdbc.update("delete from user_account where id=?", id);
    mvc.perform(get("/api/orders/{id}", order).header("Authorization", "Bearer " + token))
        .andExpect(status().isForbidden());
    unchanged();
  }

  private ResultActions detail(String id, UUID customer, String... roles) throws Exception {
    projectFixtureOrders(java.util.Map.of());
    return mvc.perform(
        get("/api/orders/{id}", id)
            .header("Authorization", "Bearer " + OrderBearer.issue(jdbc, issuer, customer, roles)));
  }

  private void unchanged() {
    assertThat(jdbc.queryForObject("select status from orders where id=?", String.class, order))
        .isEqualTo("PENDING");
    assertThat(
            jdbc.queryForObject(
                "select available from stock where product_id=?", Integer.class, product))
        .isEqualTo(7);
  }
}
