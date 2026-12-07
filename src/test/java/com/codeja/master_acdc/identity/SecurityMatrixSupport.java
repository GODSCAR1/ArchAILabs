package com.codeja.master_acdc.identity;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.codeja.master_acdc.OrderBearer;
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
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import tools.jackson.databind.ObjectMapper;

// Lab S14: sin @Import propio; el directorio de exports temporal viene de IdentityTestBeans.
abstract class SecurityMatrixSupport extends SecurityMatrixCheckoutSupport {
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
  @Autowired ObjectMapper json;
  @Autowired org.springframework.security.oauth2.jwt.JwtDecoder decoder;
  UUID customer;
  UUID foreignCustomer;
  UUID own;
  UUID foreign;
  UUID paid;
  UUID foreignPaid;
  UUID product;
  UUID blockTarget;
  UUID unblockTarget;
  @Autowired org.springframework.data.redis.core.StringRedisTemplate redis;
  @Autowired org.springframework.data.mongodb.core.MongoTemplate projectionMongo;

  @BeforeEach
  void seed_independent_resources() throws Exception {
    customer = UUID.randomUUID();
    foreignCustomer = UUID.randomUUID();
    OrderBearer.issue(jdbc, issuer, foreignCustomer, "CUSTOMER");
    product = UUID.randomUUID();
    jdbc.update("insert into stock(product_id,available) values (?,10)", product);
    stubCatalogPrice();
    own = seedOrder(customer, "PENDING");
    foreign = seedOrder(foreignCustomer, "PENDING");
    paid = seedOrder(customer, "PAID");
    foreignPaid = seedOrder(foreignCustomer, "PAID");
    seedManagementTargets();
    seedRecoveryTarget();
    Files.write(exportDirectory.resolve("pedidos.csv"), EXPORT_BYTES);
    projectFixtureOrders(Map.of());
  }

  private void seedRecoveryTarget() {
    recoveryTarget = UUID.randomUUID();
    recoveryEmail = recoveryTarget + "@example.com";
    jdbc.update(
        """
        insert into user_account(id,email,password_hash,roles,enabled,session_version)
        values (?,?,'unused','{CUSTOMER}',true,5)
        """,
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

  String orderBody() {
    return json.writeValueAsString(
        Map.of("lines", List.of(Map.of("productId", product, "quantity", 2))));
  }

  static java.util.stream.Stream<org.junit.jupiter.params.provider.Arguments>
      checkoutOperationsMatrix() {
    return SecurityMatrixCheckoutOperations.matrix();
  }

  static java.util.stream.Stream<org.junit.jupiter.params.provider.Arguments>
      deniedCheckoutOperationsMatrix() {
    return SecurityMatrixCheckoutOperations.deniedMatrix();
  }

  void exerciseCheckoutOperation(String operation, String target, String role, int code)
      throws Exception {
    org.mockito.Mockito.doReturn(java.time.Instant.parse("2026-12-07T10:15:30Z"))
        .when(spiedClock)
        .instant();
    org.mockito.Mockito.clearInvocations(spiedOrders, spiedCheckoutSagas);
    new SecurityMatrixCheckoutOperations(this, spiedClock).exercise(operation, target, role, code);
    if (code == 401 || code == 403 || "READ".equals(operation)) {
      org.mockito.Mockito.verifyNoInteractions(spiedOrders, spiedCheckoutSagas);
    }
  }

  Snapshot snapshot() {
    return new Snapshot(
        jdbc.queryForList("select * from orders order by id"),
        jdbc.queryForList("select * from order_lines order by order_id,product_id"),
        jdbc.queryForList("select * from stock order by product_id"),
        new IdentitySnapshot(
            jdbc.queryForList(
                """
                select id,email,password_hash,roles::text as roles,enabled,session_version,customer_id
                from user_account order by id
                """),
            jdbc.queryForList("select * from refresh_token order by id")),
        checkoutSnapshot());
  }

  private void seedManagementTargets() {
    blockTarget = UUID.randomUUID();
    unblockTarget = UUID.randomUUID();
    jdbc.update(
        """
        insert into user_account(id,email,password_hash,roles,enabled,session_version)
        values (?,?,'unused','{CUSTOMER}',true,5),(?,?,'unused','{CUSTOMER}',false,5)
        """,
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
        """
        insert into refresh_token(id,family_id,user_id,token_hash,created_at,expires_at,family_expires_at)
        values (?,?,?,?,now(),now()+interval '7 days',now()+interval '30 days')
        """,
        families);
  }

  @AfterEach
  void clean_independent_resources() throws IOException {
    clearCheckoutFixtures(customer, foreignCustomer);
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
        """
        delete from order_lines where order_id in (select id from orders where customer_id in (?,?))
        """,
        customer,
        foreignCustomer);
    jdbc.update("delete from orders where customer_id in (?,?)", customer, foreignCustomer);
    jdbc.update("delete from user_account where customer_id in (?,?)", customer, foreignCustomer);
    jdbc.update("delete from customers where id in (?,?)", customer, foreignCustomer);
    jdbc.update("delete from stock where product_id=?", product);
  }

  void assertProblem(org.springframework.test.web.servlet.ResultActions result, int code)
      throws Exception {
    String type =
        switch (code) {
          case 401 -> "unauthorized";
          case 403 -> "forbidden";
          case 404 -> "order-not-found";
          case 409 -> "order-not-cancellable";
          case 400 -> "invalid-order-min-version";
          case 503 -> "order-projection-pending";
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

  record Snapshot(
      List<Map<String, Object>> orders,
      List<Map<String, Object>> lines,
      List<Map<String, Object>> stock,
      IdentitySnapshot identity,
      CheckoutSnapshot checkout) {
    Snapshot copy() {
      return new Snapshot(
          new java.util.ArrayList<>(orders),
          new java.util.ArrayList<>(lines),
          new java.util.ArrayList<>(stock),
          new IdentitySnapshot(
              new java.util.ArrayList<>(identity.accounts()),
              new java.util.ArrayList<>(identity.families())),
          checkout.copy());
    }

    void assertSame(Snapshot other) {
      assertThat(other.orders).containsExactlyElementsOf(orders);
      assertThat(other.lines).containsExactlyElementsOf(lines);
      assertThat(other.stock).containsExactlyElementsOf(stock);
      assertThat(other.identity.accounts())
          .containsExactlyInAnyOrderElementsOf(identity.accounts());
      assertThat(other.identity.families())
          .containsExactlyInAnyOrderElementsOf(identity.families());
      checkout.assertSame(other.checkout);
    }
  }

  record IdentitySnapshot(List<Map<String, Object>> accounts, List<Map<String, Object>> families) {}

  static java.util.stream.Stream<org.junit.jupiter.params.provider.Arguments> minVersionMatrix() {
    var roles = List.of("Anónimo", "CUSTOMER", "CATALOG_MANAGER", "SUPPORT", "ADMIN");
    Map<String, List<Integer>> matrix =
        Map.of(
            "own", List.of(401, 200, 403, 200, 200),
            "foreign", List.of(401, 404, 403, 200, 200),
            "missing", List.of(401, 503, 403, 503, 503),
            "skeleton", List.of(401, 503, 403, 503, 503),
            "none", List.of(401, 404, 403, 200, 200),
            "stale", List.of(401, 503, 403, 503, 503),
            "invalid", List.of(401, 400, 403, 400, 400));
    return matrix.entrySet().stream()
        .flatMap(
            entry ->
                java.util.stream.IntStream.range(0, roles.size())
                    .mapToObj(
                        i ->
                            org.junit.jupiter.params.provider.Arguments.of(
                                entry.getKey(), roles.get(i), entry.getValue().get(i))));
  }

  MockHttpServletRequestBuilder minVersionRequest(String target, String role) {
    UUID id =
        switch (target) {
          case "foreign" -> foreign;
          case "missing" -> UUID.randomUUID();
          case "skeleton" -> projectionSkeleton();
          default -> own;
        };
    var request =
        org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get(
                "/api/orders/{id}", id)
            .param(
                "minVersion", "invalid".equals(target) ? "0" : "stale".equals(target) ? "3" : "1");
    if (!"Anónimo".equals(role)) {
      request.header(
          "Authorization",
          "none".equals(target)
              ? "Bearer " + OrderBearer.issue(jdbc, issuer, null, role)
              : bearer(role));
    }
    return request;
  }

  private UUID projectionSkeleton() {
    UUID id = UUID.randomUUID();
    projectionMongo.insert(
        new org.bson.Document("_id", id)
            .append("customerId", customer)
            .append("snapshotComplete", false)
            .append("version", 0),
        "order_details");
    return id;
  }
}
