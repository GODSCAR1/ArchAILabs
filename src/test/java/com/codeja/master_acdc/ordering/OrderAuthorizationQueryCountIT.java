package com.codeja.master_acdc.ordering;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.codeja.master_acdc.OrderBearer;
import com.codeja.master_acdc.identity.IdentityIntegrationSupport;
import com.codeja.master_acdc.identity.domain.port.AccessTokenIssuer;
import jakarta.persistence.EntityManager;
import jakarta.persistence.EntityManagerFactory;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.UUID;
import java.util.stream.IntStream;
import org.hibernate.SessionFactory;
import org.hibernate.stat.Statistics;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

class OrderAuthorizationQueryCountIT extends IdentityIntegrationSupport {
  private static final int ORDER_COUNT = 120;
  private static final int OWN_COUNT = 60;
  private final UUID owner = UUID.randomUUID();
  private final UUID other = UUID.randomUUID();
  @Autowired private JdbcTemplate jdbc;
  @Autowired private MockMvc mvc;
  @Autowired private AccessTokenIssuer issuer;
  @Autowired private EntityManager entityManager;
  @Autowired private EntityManagerFactory factory;
  @Autowired private PlatformTransactionManager manager;
  @Autowired private org.springframework.security.oauth2.jwt.JwtDecoder decoder;

  @BeforeEach
  void seed_more_orders_than_batch_size() {
    jdbc.update("delete from order_lines");
    jdbc.update("delete from orders");
    jdbc.update("insert into customers(id,name) values (?, 'Owner'), (?, 'Other')", owner, other);
    List<Object[]> orders =
        IntStream.range(0, ORDER_COUNT)
            .mapToObj(
                index -> new Object[] {idFor(index), index < OWN_COUNT ? owner : other, "PAID"})
            .toList();
    List<Object[]> lines =
        IntStream.range(0, ORDER_COUNT)
            .mapToObj(index -> new Object[] {idFor(index), idFor(ORDER_COUNT), 3})
            .toList();
    jdbc.batchUpdate("insert into orders(id,customer_id,status) values (?,?,?)", orders);
    jdbc.batchUpdate("insert into order_lines(order_id,product_id,quantity) values (?,?,?)", lines);
    projectFixtureOrders(java.util.Map.of());
  }

  @ParameterizedTest(name = "{0}: PK de cuenta + proyección")
  @ValueSource(strings = {"CUSTOMER", "SUPPORT"})
  void should_use_at_most_two_statements_when_http_lists_120_own_and_foreign_orders(String role)
      throws Exception {
    boolean own = "CUSTOMER".equals(role);
    String token = OrderBearer.issue(jdbc, issuer, own ? owner : null, role);
    decoder.decode(token);
    Statistics statistics = clearStatistics();
    try (var capture = new OrderReadSqlCapture()) {
      mvc.perform(
              get("/api/orders").param("status", "PAID").header("Authorization", "Bearer " + token))
          .andExpect(status().isOk())
          .andExpect(jsonPath("$.length()").value(own ? OWN_COUNT : ORDER_COUNT))
          .andExpect(jsonPath("$[0].lineCount").value(1))
          .andExpect(jsonPath("$[0].totalUnits").value(3));
      assertThat(capture.hibernate()).hasSize(1).allMatch(sql -> sql.contains("user_account"));
      assertThat(capture.jdbc()).isEmpty();
    }
    assertThat(statistics.getPrepareStatementCount())
        .as("Solo PK de cuenta; cero SQL de datos de pedidos")
        .isEqualTo(1);
    assertThat(statistics.getEntityLoadCount()).isZero();
  }

  @Test
  void should_skip_identity_and_orders_when_http_actor_lacks_read_permission() throws Exception {
    String token = OrderBearer.issue(jdbc, issuer, owner, "CATALOG_MANAGER");
    decoder.decode(token);
    Statistics statistics = clearStatistics();
    mvc.perform(
            get("/api/orders")
                .param("status", "invalid")
                .header("Authorization", "Bearer " + token))
        .andExpect(status().isForbidden())
        .andExpect(jsonPath("$.type").value("https://api.master-acdc.dev/problems/forbidden"));
    assertThat(statistics.getPrepareStatementCount()).isZero();
  }

  @Test
  void should_only_resolve_account_when_customer_has_no_association() throws Exception {
    String token = OrderBearer.issue(jdbc, issuer, null, "CUSTOMER");
    decoder.decode(token);
    Statistics statistics = clearStatistics();
    mvc.perform(
            get("/api/orders").param("status", "PAID").header("Authorization", "Bearer " + token))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$").isEmpty());
    assertThat(statistics.getPrepareStatementCount()).isEqualTo(1);
  }

  private Statistics clearStatistics() {
    new TransactionTemplate(manager)
        .executeWithoutResult(
            status -> {
              entityManager.flush();
              entityManager.clear();
            });
    Statistics statistics = factory.unwrap(SessionFactory.class).getStatistics();
    statistics.clear();
    return statistics;
  }

  private UUID idFor(int index) {
    return UUID.nameUUIDFromBytes(("order-auth-count-" + index).getBytes(StandardCharsets.UTF_8));
  }
}
