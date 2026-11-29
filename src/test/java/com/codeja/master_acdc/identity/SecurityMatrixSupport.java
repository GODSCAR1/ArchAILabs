package com.codeja.master_acdc.identity;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.codeja.master_acdc.OrderBearer;
import com.codeja.master_acdc.catalog.infrastructure.adapters.out.mongo.CatalogProduct;
import com.codeja.master_acdc.identity.domain.port.AccessTokenIssuer;
import com.codeja.master_acdc.identity.infrastructure.adapters.out.notification.InMemoryPasswordResetNotifier;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.cache.CacheManager;
import org.springframework.data.mongodb.core.MongoTemplate;
import org.springframework.data.mongodb.core.query.Criteria;
import org.springframework.data.mongodb.core.query.Query;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import tools.jackson.databind.ObjectMapper;

// Lab S14: sin @Import propio; el directorio de exports temporal viene de IdentityTestBeans.
abstract class SecurityMatrixSupport extends IdentityIntegrationSupport {
  // Lab S13 (H2): recuperación y exports en la matriz.
  static final String RECOVERED_PASSWORD = "Unique!67890Z";
  static final byte[] EXPORT_BYTES = "id,total\n1,2\n".getBytes(StandardCharsets.UTF_8);

  @Autowired Path exportDirectory;
  @Autowired InMemoryPasswordResetNotifier notifier;
  UUID recoveryTarget;
  String recoveryEmail;

  @Autowired MockMvc mvc;
  @Autowired JdbcTemplate jdbc;
  @Autowired AccessTokenIssuer issuer;
  @Autowired MongoTemplate mongo;
  @Autowired CacheManager caches;
  @Autowired ObjectMapper json;
  @Autowired org.springframework.security.oauth2.jwt.JwtDecoder decoder;
  UUID customer;
  UUID foreignCustomer;
  UUID own;
  UUID foreign;
  UUID paid;
  UUID foreignPaid;
  UUID product;
  String newSku;
  String manager;
  UUID blockTarget;
  UUID unblockTarget;
  @Autowired org.springframework.data.redis.core.StringRedisTemplate redis;

  @BeforeEach
  void seed_independent_resources() throws Exception {
    customer = UUID.randomUUID();
    foreignCustomer = UUID.randomUUID();
    manager = bearer("CATALOG_MANAGER");
    OrderBearer.issue(jdbc, issuer, foreignCustomer, "CUSTOMER");
    newSku = "MATRIX-" + UUID.randomUUID().toString().toUpperCase(java.util.Locale.ROOT);
    removeProduct("A01");
    var created =
        mvc.perform(createProduct("A01").header("Authorization", manager))
            .andExpect(status().isCreated())
            .andReturn();
    product =
        UUID.fromString(
            json.readTree(created.getResponse().getContentAsString()).get("id").asString());
    jdbc.update("insert into stock(product_id,available) values (?,10)", product);
    own = seedOrder(customer, "PENDING");
    foreign = seedOrder(foreignCustomer, "PENDING");
    paid = seedOrder(customer, "PAID");
    foreignPaid = seedOrder(foreignCustomer, "PAID");
    seedManagementTargets();
    seedRecoveryTarget();
    Files.write(exportDirectory.resolve("pedidos.csv"), EXPORT_BYTES);
  }

  private void seedRecoveryTarget() {
    recoveryTarget = UUID.randomUUID();
    recoveryEmail = recoveryTarget + "@example.com";
    jdbc.update(
        "insert into user_account(id,email,password_hash,roles,enabled,session_version) values"
            + " (?,?,'unused','{CUSTOMER}',true,5)",
        recoveryTarget,
        recoveryEmail);
  }

  MockHttpServletRequestBuilder resetRequest() {
    return post("/api/auth/password-reset/request")
        .contentType("application/json")
        .content(json.writeValueAsString(Map.of("email", recoveryEmail)));
  }

  MockHttpServletRequestBuilder resetConfirm(String token) {
    return post("/api/auth/password-reset/confirm")
        .contentType("application/json")
        .content(
            json.writeValueAsString(
                Map.of("email", recoveryEmail, "token", token, "newPassword", RECOVERED_PASSWORD)));
  }

  /** Token vigente del destinatario, obtenido por el canal de notificación (no del actor). */
  String issueResetToken() throws Exception {
    mvc.perform(resetRequest().secure(true)).andExpect(status().isAccepted());
    return notifier.lastMessageFor(recoveryEmail).orElseThrow().token();
  }

  private UUID seedOrder(UUID owner, String state) {
    UUID id = UUID.randomUUID();
    jdbc.update("insert into orders(id,customer_id,status) values (?,?,?)", id, owner, state);
    jdbc.update(
        "insert into order_lines(order_id,product_id,quantity) values (?,?,2)", id, product);
    return id;
  }

  String bearer(String... roles) {
    String token = OrderBearer.issue(jdbc, issuer, customer, roles);
    decoder.decode(token);
    return "Bearer " + token;
  }

  MockHttpServletRequestBuilder createProduct(String sku) {
    return post("/api/products")
        .contentType("application/json")
        .content(json.writeValueAsString(Map.of("sku", sku, "name", "Matrix", "price", 100)));
  }

  String orderBody() {
    return json.writeValueAsString(
        Map.of("lines", List.of(Map.of("productId", product, "quantity", 2))));
  }

  Snapshot snapshot() {
    return new Snapshot(
        jdbc.queryForList("select * from orders order by id"),
        jdbc.queryForList("select * from order_lines order by order_id,product_id"),
        jdbc.queryForList("select * from stock order by product_id"),
        mongo.findAll(CatalogProduct.class),
        new IdentitySnapshot(
            jdbc.queryForList(
                "select id,email,password_hash,roles::text as"
                    + " roles,enabled,session_version,customer_id from user_account order by id"),
            jdbc.queryForList("select * from refresh_token order by id")));
  }

  private void seedManagementTargets() {
    blockTarget = UUID.randomUUID();
    unblockTarget = UUID.randomUUID();
    jdbc.update(
        "insert into user_account(id,email,password_hash,roles,enabled,session_version) values"
            + " (?,?,'unused','{CUSTOMER}',true,5),(?,?,'unused','{CUSTOMER}',false,5)",
        blockTarget,
        blockTarget + "@example.com",
        unblockTarget,
        unblockTarget + "@example.com");
    var families =
        java.util.stream.Stream.of(blockTarget, unblockTarget)
            .flatMap(
                id ->
                    java.util.stream.IntStream.range(0, 2)
                        .mapToObj(
                            index ->
                                new Object[] {
                                  UUID.randomUUID(),
                                  UUID.randomUUID(),
                                  id,
                                  UUID.randomUUID().toString().replace("-", "").repeat(2)
                                }))
            .toList();
    jdbc.batchUpdate(
        "insert into"
            + " refresh_token(id,family_id,user_id,token_hash,created_at,expires_at,family_expires_at)"
            + " values (?,?,?,?,now(),now()+interval '7 days',now()+interval '30 days')",
        families);
  }

  @AfterEach
  void clean_independent_resources() throws IOException {
    jdbc.update("delete from password_reset_token where user_id=?", recoveryTarget);
    jdbc.update("delete from refresh_token where user_id=?", recoveryTarget);
    jdbc.update("delete from user_account where id=?", recoveryTarget);
    redis.delete(
        com.codeja.master_acdc.identity.infrastructure.adapters.out.redis.RedisSessionVersions
                .PREFIX
            + recoveryTarget);
    Files.deleteIfExists(exportDirectory.resolve("pedidos.csv"));
    jdbc.update("delete from refresh_token where user_id in (?,?)", blockTarget, unblockTarget);
    jdbc.update("delete from user_account where id in (?,?)", blockTarget, unblockTarget);
    redis.delete(
        List.of(
            com.codeja.master_acdc.identity.infrastructure.adapters.out.redis.RedisSessionVersions
                    .PREFIX
                + blockTarget,
            com.codeja.master_acdc.identity.infrastructure.adapters.out.redis.RedisSessionVersions
                    .PREFIX
                + unblockTarget));
    jdbc.update(
        "delete from order_confirmation_outbox where order_id in (select id from orders where"
            + " customer_id in (?,?))",
        customer,
        foreignCustomer);
    jdbc.update(
        "delete from order_lines where order_id in (select id from orders where customer_id in"
            + " (?,?))",
        customer,
        foreignCustomer);
    jdbc.update("delete from orders where customer_id in (?,?)", customer, foreignCustomer);
    jdbc.update("delete from user_account where customer_id in (?,?)", customer, foreignCustomer);
    jdbc.update("delete from customers where id in (?,?)", customer, foreignCustomer);
    jdbc.update("delete from stock where product_id=?", product);
    removeProduct("A01");
    removeProduct(newSku);
  }

  private void removeProduct(String sku) {
    mongo.remove(Query.query(Criteria.where("sku").is(sku)), CatalogProduct.class);
    caches.getCache("products").evict(sku);
  }

  void assertProblem(org.springframework.test.web.servlet.ResultActions result, int code)
      throws Exception {
    String type =
        switch (code) {
          case 401 -> "unauthorized";
          case 403 -> "forbidden";
          case 404 -> "order-not-found";
          default -> throw new IllegalArgumentException("Unexpected rejection: " + code);
        };
    result
        .andExpect(
            org.springframework.test.web.servlet.result.MockMvcResultMatchers.content()
                .contentTypeCompatibleWith("application/problem+json"))
        .andExpect(
            org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath("$.status")
                .value(code))
        .andExpect(
            org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath("$.type")
                .value("https://api.master-acdc.dev/problems/" + type));
  }

  static java.util.stream.Stream<org.junit.jupiter.params.provider.Arguments> confirmationMatrix() {
    return java.util.stream.Stream.of(
        org.junit.jupiter.params.provider.Arguments.of("Anónimo", false, 401),
        org.junit.jupiter.params.provider.Arguments.of("CUSTOMER", false, 200),
        org.junit.jupiter.params.provider.Arguments.of("CUSTOMER", true, 404),
        org.junit.jupiter.params.provider.Arguments.of("CATALOG_MANAGER", false, 403),
        org.junit.jupiter.params.provider.Arguments.of("SUPPORT", false, 403),
        org.junit.jupiter.params.provider.Arguments.of("ADMIN", false, 403));
  }

  @org.junit.jupiter.params.ParameterizedTest
  @org.junit.jupiter.params.provider.MethodSource("confirmationMatrix")
  @DisplayName("Matriz de confirmación")
  void should_enforce_confirmation_matrix_when_identity_and_ownership_vary(
      String role, boolean other, int code) throws Exception {
    var request = post("/api/orders/{id}/confirmation", other ? foreign : own).secure(true);
    if (!"Anónimo".equals(role)) {
      request.header("Authorization", bearer(role));
    }
    stubAuthorization();
    stubCatalogPrice();
    var before = snapshot();
    var result = mvc.perform(request).andExpect(status().is(code));
    if (code != 200) {
      assertProblem(result, code);
      before.assertSame(snapshot());
      assertPaymentRequests(0);
    } else {
      assertThat(jdbc.queryForObject("select status from orders where id=?", String.class, own))
          .isEqualTo("PAID");
      assertThat(
              jdbc.queryForObject(
                  "select available from stock where product_id=?", Integer.class, product))
          .isEqualTo(10);
      assertPaymentRequests(1);
    }
  }

  @org.junit.jupiter.api.Test
  @DisplayName("Lectura global no permite confirmar un pedido ajeno")
  void should_hide_foreign_order_when_customer_also_has_global_read() throws Exception {
    String authorization = bearer("CUSTOMER", "SUPPORT");
    stubAuthorization();
    stubCatalogPrice();
    var before = snapshot();
    var result =
        mvc.perform(
                post("/api/orders/{id}/confirmation", foreign)
                    .header("Authorization", authorization))
            .andExpect(status().isNotFound());
    assertProblem(result, 404);
    before.assertSame(snapshot());
    assertPaymentRequests(0);
  }

  private void assertPaymentRequests(int count) {
    wiremock()
        .verifyThat(
            count,
            com.github.tomakehurst.wiremock.client.WireMock.postRequestedFor(
                com.github.tomakehurst.wiremock.client.WireMock.urlEqualTo("/authorizations")));
  }

  // Lab S23 (ADR 0017): el precio ya no se lee en proceso; catalog-service lo sirve por HTTP.
  // Mismo producto y precio que crea la preparación (A01, 100).
  private void stubCatalogPrice() {
    wiremock()
        .register(
            com.github.tomakehurst.wiremock.client.WireMock.get(
                    com.github.tomakehurst.wiremock.client.WireMock.urlPathEqualTo(
                        "/internal/catalog/prices"))
                .willReturn(
                    com.github.tomakehurst.wiremock.client.WireMock.okJson(
                        "[{\"id\":\"" + product + "\",\"sku\":\"A01\",\"amount\":100}]")));
  }

  private void stubAuthorization() {
    wiremock()
        .register(
            com.github.tomakehurst.wiremock.client.WireMock.post(
                    com.github.tomakehurst.wiremock.client.WireMock.urlEqualTo("/authorizations"))
                .willReturn(
                    com.github.tomakehurst.wiremock.client.WireMock.aResponse()
                        .withStatus(200)
                        .withHeader("Content-Type", "application/json")
                        .withBody("{\"status\":\"AUTHORIZED\"}")));
  }

  record Snapshot(
      List<Map<String, Object>> orders,
      List<Map<String, Object>> lines,
      List<Map<String, Object>> stock,
      List<CatalogProduct> products,
      IdentitySnapshot identity) {
    Snapshot copy() {
      return new Snapshot(
          new java.util.ArrayList<>(orders),
          new java.util.ArrayList<>(lines),
          new java.util.ArrayList<>(stock),
          new java.util.ArrayList<>(products),
          new IdentitySnapshot(
              new java.util.ArrayList<>(identity.accounts()),
              new java.util.ArrayList<>(identity.families())));
    }

    void assertSame(Snapshot other) {
      assertThat(other.orders).containsExactlyElementsOf(orders);
      assertThat(other.lines).containsExactlyElementsOf(lines);
      assertThat(other.stock).containsExactlyElementsOf(stock);
      assertThat(other.products).containsExactlyInAnyOrderElementsOf(products);
      assertThat(other.identity.accounts())
          .containsExactlyInAnyOrderElementsOf(identity.accounts());
      assertThat(other.identity.families())
          .containsExactlyInAnyOrderElementsOf(identity.families());
    }
  }

  record IdentitySnapshot(List<Map<String, Object>> accounts, List<Map<String, Object>> families) {}
}
