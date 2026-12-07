package com.codeja.master_acdc.identity;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockHttpSession;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.web.context.HttpSessionSecurityContextRepository;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;

class ApiSecurityIT extends AuthHttpSupport {
  private UUID product;

  @BeforeEach
  void seed_stock() {
    product = UUID.randomUUID();
    jdbc.update("insert into stock(product_id, available) values (?, 2)", product);
  }

  @Test
  void should_return_problem_without_changes_when_request_body_is_missing_or_malformed()
      throws Exception {
    var browser = session();
    var accounts = accounts();
    var before = business();
    for (String path :
        List.of(
            "/api/auth/register",
            "/api/auth/login",
            "/api/auth/password-reset/request",
            "/api/auth/password-reset/confirm",
            "/api/users/me/password")) {
      for (String body : List.of("", "{")) {
        mvc.perform(
                authorizedPost(path)
                    .header("Authorization", "Bearer " + browser.access())
                    .content(body))
            .andExpect(status().isBadRequest())
            .andExpect(
                content()
                    .contentTypeCompatibleWith(
                        org.springframework.http.MediaType.APPLICATION_PROBLEM_JSON))
            .andExpect(jsonPath("$.title").value("Invalid request"))
            .andExpect(jsonPath("$.detail").value("request body is missing or malformed"));
        assertThat(accounts()).isEqualTo(accounts);
        assertThat(business()).isEqualTo(before);
      }
    }
  }

  private List<Map<String, Object>> accounts() {
    return jdbc.queryForList(
        """
        select id, email, password_hash, roles::text as roles, enabled, session_version, customer_id
        from user_account order by id
        """);
  }

  @Test
  void should_require_authentication_when_auth_route_is_not_public() throws Exception {
    problem(get("/api/auth/login").secure(true), 401, "unauthorized");
    problem(authorizedPost("/api/auth/login/extra"), 401, "unauthorized");
  }

  @Test
  @DisplayName("Reserva bajo products no es pública")
  void should_reject_before_inventory_when_nested_reservation_is_anonymous() throws Exception {
    var before = business();
    problem(reservation(), 401, "unauthorized");
    assertThat(business()).isEqualTo(before);
  }

  @Test
  void should_deny_other_methods_when_jwks_only_allows_public_get() throws Exception {
    problem(post("/.well-known/jwks.json").secure(true), 403, "forbidden");
  }

  @Test
  @DisplayName("Sesión HTTP no sustituye bearer")
  void should_ignore_session_identity_when_bearer_is_absent() throws Exception {
    var before = business();
    var context = SecurityContextHolder.createEmptyContext();
    context.setAuthentication(
        UsernamePasswordAuthenticationToken.authenticated("old-session", "unused", List.of()));
    var session = new MockHttpSession();
    session.setAttribute(HttpSessionSecurityContextRepository.SPRING_SECURITY_CONTEXT_KEY, context);
    problem(
        get("/api/orders").secure(true).param("status", "PAID").session(session),
        401,
        "unauthorized");
    assertThat(business()).isEqualTo(before);
  }

  @Test
  @DisplayName("Error bearer conserva challenge y formato")
  void should_preserve_protocol_error_when_bearer_is_invalid() throws Exception {
    var before = business();
    problem(
            get("/api/orders")
                .secure(true)
                .param("status", "PAID")
                .header("Authorization", "Bearer invalid"),
            401,
            "unauthorized")
        .andExpect(
            header()
                .string(
                    "WWW-Authenticate",
                    org.hamcrest.Matchers.startsWith("Bearer error=\"invalid_token\"")));
    assertThat(business()).isEqualTo(before);
  }

  @Test
  @DisplayName("Error CSRF conserva formato de problema")
  void should_use_denied_handler_when_public_logout_has_no_csrf() throws Exception {
    var browser = session();
    var before = business();
    var families = tokens(browser.user());
    problem(post("/api/auth/logout").secure(true).cookie(browser.refresh()), 403, "forbidden");
    assertThat(tokens(browser.user())).isEqualTo(families);
    assertThat(business()).isEqualTo(before);
  }

  @Test
  @DisplayName("Pedido anónimo se rechaza antes de validar cabecera")
  void should_authenticate_before_header_validation_when_order_is_anonymous() throws Exception {
    var before = business();
    problem(authorizedPost("/api/orders").content("{\"lines\":[]}"), 401, "unauthorized");
    assertThat(business()).isEqualTo(before);
  }

  @Test
  @DisplayName("Pedido autenticado deriva cliente de la cuenta")
  void should_derive_customer_when_order_has_bearer_without_customer_header() throws Exception {
    var browser = session();
    var before = business();
    problem(
        authorizedPost("/api/orders")
            .header("Authorization", "Bearer " + browser.access())
            .content("{\"lines\":[]}"),
        422,
        "empty-order");
    assertThat(business()).isEqualTo(before);
    UUID customer =
        jdbc.queryForObject(
            "select customer_id from user_account where id=?", UUID.class, browser.user());
    wiremock()
        .register(
            com.github.tomakehurst.wiremock.client.WireMock.get(
                    com.github.tomakehurst.wiremock.client.WireMock.urlPathEqualTo(
                        "/internal/catalog/prices"))
                .willReturn(
                    com.github.tomakehurst.wiremock.client.WireMock.okJson(
                        "[{\"id\":\"" + product + "\",\"sku\":\"SKU\",\"amount\":100}]")));
    mvc.perform(
            authorizedPost("/api/orders")
                .header("Authorization", "Bearer " + browser.access())
                .header("X-Customer-Id", customer)
                .content("{\"lines\":[{\"productId\":\"" + product + "\",\"quantity\":1}]}"))
        .andExpect(status().isAccepted())
        .andExpect(header().string("Location", org.hamcrest.Matchers.startsWith("/api/orders/")))
        .andExpect(jsonPath("$.customerId").doesNotExist());
  }

  @Test
  @DisplayName("Listado y cancelación requieren JWT")
  void should_not_change_orders_when_listing_or_cancelling_is_anonymous() throws Exception {
    var before = business();
    problem(get("/api/orders").secure(true).param("status", "PAID"), 401, "unauthorized");
    problem(
        authorizedPost("/api/orders/" + UUID.randomUUID() + "/cancellation"), 401, "unauthorized");
    assertThat(business()).isEqualTo(before);
  }

  @Test
  @DisplayName("Reserva anónima no llega al inventario")
  void should_preserve_stock_when_reservation_lacks_jwt() throws Exception {
    var before = business();
    problem(reservation(), 401, "unauthorized");
    assertThat(business()).isEqualTo(before);
  }

  @Test
  @DisplayName("Reserva con JWT conserva contrato de éxito")
  void should_decrement_stock_when_reservation_has_real_jwt() throws Exception {
    var browser = catalogManagerSession();
    var orders = jdbc.queryForList("select * from orders order by id");
    mvc.perform(reservation().header("Authorization", "Bearer " + browser.access()))
        .andExpect(status().isCreated())
        .andExpect(jsonPath("$.productId").value(product.toString()))
        .andExpect(jsonPath("$.units").value(1))
        .andExpect(jsonPath("$.available").value(1));
    assertThat(
            jdbc.queryForObject(
                "select available from stock where product_id=?", Integer.class, product))
        .isEqualTo(1);
    assertThat(jdbc.queryForList("select * from orders order by id")).isEqualTo(orders);
  }

  private Browser catalogManagerSession() throws Exception {
    var browser = session();
    jdbc.update(
        "update user_account set roles=ARRAY['CATALOG_MANAGER'] where id=?", browser.user());
    String email =
        jdbc.queryForObject(
            "select email from user_account where id=?", String.class, browser.user());
    return browser(browser.user(), login(email, PASSWORD).andExpect(status().isOk()).andReturn());
  }

  @Test
  void should_preserve_business_state_when_customer_lacks_write_permissions() throws Exception {
    var browser = session();
    var before = business();
    problem(reservation().header("Authorization", "Bearer " + browser.access()), 403, "forbidden");
    assertThat(business()).isEqualTo(before);
  }

  @Test
  void should_require_admin_role_when_request_targets_administration() throws Exception {
    problem(get("/api/admin/users").secure(true), 401, "unauthorized");
    var browser = session();
    problem(
        get("/api/admin/users").secure(true).header("Authorization", "Bearer " + browser.access()),
        403,
        "forbidden");
  }

  private MockHttpServletRequestBuilder reservation() {
    return authorizedPost("/api/products/" + product + "/reservations").content("{\"units\":1}");
  }

  private List<List<Map<String, Object>>> business() {
    return List.of(
        jdbc.queryForList("select * from orders order by id"),
        jdbc.queryForList("select * from stock order by product_id"));
  }
}
