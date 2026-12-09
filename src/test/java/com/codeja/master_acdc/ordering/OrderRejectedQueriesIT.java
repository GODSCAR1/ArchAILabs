package com.codeja.master_acdc.ordering;

import static com.github.tomakehurst.wiremock.client.WireMock.getRequestedFor;
import static com.github.tomakehurst.wiremock.client.WireMock.urlPathEqualTo;
import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.codeja.master_acdc.OrderBearer;
import com.codeja.master_acdc.identity.IdentityIntegrationSupport;
import com.codeja.master_acdc.identity.SqlCapture;
import com.codeja.master_acdc.identity.domain.port.AccessTokenIssuer;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.web.servlet.MockMvc;
import tools.jackson.databind.json.JsonMapper;

class OrderRejectedQueriesIT extends IdentityIntegrationSupport {
  private static final JsonMapper JSON = JsonMapper.builder().build();
  private final UUID customer = UUID.randomUUID();
  private final UUID rejected = UUID.randomUUID();
  private final UUID pending = UUID.randomUUID();
  private final UUID product = UUID.randomUUID();
  @Autowired private JdbcTemplate jdbc;
  @Autowired private MockMvc mvc;
  @Autowired private AccessTokenIssuer issuer;
  private String token;

  @BeforeEach
  void prepare_rejected_view() {
    token = OrderBearer.issue(jdbc, issuer, customer, "CUSTOMER");
    insertOrder(rejected);
    insertOrder(pending);
    jdbc.update("insert into stock(product_id, available) values (?, 7)", product);
    projectFixtureOrders(Map.of(product, "Producto"));
    appendRejection(rejected);
    awaitOrderProjections();
  }

  @Test
  @DisplayName("Detalle de un pedido rechazado incluye su motivo")
  void should_return_rejected_status_with_reason_when_owner_requests_detail() throws Exception {
    SqlCapture.start();
    try {
      mvc.perform(get("/api/orders/{id}", rejected).header("Authorization", "Bearer " + token))
          .andExpect(status().isOk())
          .andExpect(jsonPath("$.id").value(rejected.toString()))
          .andExpect(jsonPath("$.status").value("REJECTED"))
          .andExpect(jsonPath("$.lines[0].productId").value(product.toString()))
          .andExpect(jsonPath("$.lines[0].quantity").value(3))
          .andExpect(jsonPath("$.lines[0].productName").value("Producto"))
          .andExpect(jsonPath("$.catalogAvailable").value(true))
          .andExpect(jsonPath("$.rejectionReason").value("INSUFFICIENT_STOCK"))
          .andExpect(jsonPath("$.reason").doesNotExist())
          .andExpect(jsonPath("$.sagaId").doesNotExist())
          .andExpect(jsonPath("$.version").doesNotExist())
          .andExpect(jsonPath("$.history").doesNotExist());
    } finally {
      assertReadsNoWriteTables(SqlCapture.statements());
      SqlCapture.stop();
    }
    assertThat(wiremock().find(getRequestedFor(urlPathEqualTo("/internal/catalog/products"))))
        .isEmpty();
    String foreign = OrderBearer.issue(jdbc, issuer, UUID.randomUUID(), "CUSTOMER");
    mvc.perform(get("/api/orders/{id}", rejected).header("Authorization", "Bearer " + foreign))
        .andExpect(status().isNotFound());
    assertThat(
            jdbc.queryForObject("select status from orders where id = ?", String.class, rejected))
        .isEqualTo("PENDING");
    assertThat(
            jdbc.queryForObject(
                "select available from stock where product_id = ?", Integer.class, product))
        .isEqualTo(7);
  }

  @Test
  @DisplayName("Listado acepta el filtro de rechazados")
  void should_list_only_rejected_orders_when_filtering_by_rejected() throws Exception {
    mvc.perform(
            get("/api/orders")
                .param("status", "REJECTED")
                .header("Authorization", "Bearer " + token))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.length()").value(1))
        .andExpect(jsonPath("$[0].id").value(rejected.toString()))
        .andExpect(jsonPath("$[0].customerName").value("Order fixture"))
        .andExpect(jsonPath("$[0].lineCount").value(1))
        .andExpect(jsonPath("$[0].totalUnits").value(3))
        .andExpect(jsonPath("$[0].reason").doesNotExist())
        .andExpect(jsonPath("$[0].sagaId").doesNotExist());
    assertThat(jdbc.queryForObject("select status from orders where id = ?", String.class, pending))
        .isEqualTo("PENDING");
  }

  private void insertOrder(UUID order) {
    jdbc.update(
        "insert into orders(id, customer_id, status) values (?, ?, 'PENDING')", order, customer);
    jdbc.update(
        "insert into order_lines(order_id, product_id, quantity) values (?, ?, 3)", order, product);
  }

  private void appendRejection(UUID order) {
    var line = Map.of("productId", product.toString(), "quantity", 3);
    var payload =
        Map.of(
            "fromStatus", "PENDING",
            "toStatus", "REJECTED",
            "sagaId", UUID.randomUUID().toString(),
            "reason", "INSUFFICIENT_STOCK",
            "lines", List.of(line));
    var event =
        Map.of(
            "eventId",
            UUID.randomUUID().toString(),
            "type",
            "OrderRejected",
            "version",
            1,
            "occurredAt",
            Instant.parse("2026-12-03T10:15:30Z").toString(),
            "orderId",
            order.toString(),
            "aggregateVersion",
            2,
            "payload",
            payload);
    jdbc.update(
        """
        insert into outbox_event
        (aggregate_id, aggregate_version, event_type, payload, occurred_at, message)
        values (?, 2, 'OrderRejected', '{}'::jsonb, now() - interval '3 seconds', cast(? as jsonb))
        """,
        order,
        JSON.writeValueAsString(event));
  }

  private static void assertReadsNoWriteTables(java.util.List<String> statements) {
    assertThat(statements)
        .allMatch(
            sql ->
                !sql.toLowerCase(java.util.Locale.ROOT).contains("from orders")
                    && !sql.contains("order_lines")
                    && !sql.contains("from stock"));
  }
}
