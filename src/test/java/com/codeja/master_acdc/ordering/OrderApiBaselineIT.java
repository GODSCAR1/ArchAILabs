package com.codeja.master_acdc.ordering;

import static com.github.tomakehurst.wiremock.client.WireMock.getRequestedFor;
import static com.github.tomakehurst.wiremock.client.WireMock.okJson;
import static com.github.tomakehurst.wiremock.client.WireMock.urlPathEqualTo;
import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import ch.qos.logback.classic.Level;
import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
import com.codeja.master_acdc.IntegrationTest;
import com.codeja.master_acdc.OrderBearer;
import com.codeja.master_acdc.identity.SqlCapture;
import com.codeja.master_acdc.identity.domain.port.AccessTokenIssuer;
import java.util.List;
import java.util.UUID;
import java.util.stream.IntStream;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;

class OrderApiBaselineIT extends IntegrationTest {
  private static final org.slf4j.Logger LOG = LoggerFactory.getLogger(OrderApiBaselineIT.class);
  private final UUID customer = UUID.randomUUID();
  private final UUID product = UUID.randomUUID();
  @Autowired private JdbcTemplate jdbc;
  @Autowired private MockMvc mvc;
  @Autowired private AccessTokenIssuer issuer;

  @Test
  @DisplayName("GET de pedidos sin lecturas de datos de escritura")
  void should_measure_http_reads_when_customer_has_twenty_paid_orders() throws Exception {
    String token = OrderBearer.issue(jdbc, issuer, customer, "CUSTOMER");
    List<UUID> orders = IntStream.range(0, 20).mapToObj(i -> UUID.randomUUID()).toList();
    for (UUID order : orders) {
      jdbc.update(
          "insert into orders (id, customer_id, status) values (?, ?, 'PAID')", order, customer);
      jdbc.update(
          "insert into order_lines (order_id, product_id, quantity) values (?, ?, 3)",
          order,
          product);
    }
    wiremock()
        .register(
            com.github.tomakehurst.wiremock.client.WireMock.get(
                    urlPathEqualTo("/internal/catalog/products"))
                .willReturn(
                    okJson(
                        "[{\"id\":\"" + product + "\",\"sku\":\"SKU\",\"name\":\"Producto\"}]")));
    MockHttpServletRequestBuilder list =
        get("/api/orders").param("status", "PAID").header("Authorization", "Bearer " + token);
    MockHttpServletRequestBuilder detail =
        get("/api/orders/{id}", orders.getFirst()).header("Authorization", "Bearer " + token);
    projectFixtureOrders(java.util.Map.of(product, "Producto"));
    mvc.perform(list).andExpect(status().isOk());
    mvc.perform(detail).andExpect(status().isOk());
    measure("list", list, false);
    measure("detail", detail, true);
  }

  private void measure(String label, MockHttpServletRequestBuilder request, boolean detail)
      throws Exception {
    Logger logger = (Logger) LoggerFactory.getLogger("org.springframework.jdbc.core.JdbcTemplate");
    Level previous = logger.getLevel();
    ListAppender<ILoggingEvent> appender = new ListAppender<>();
    appender.start();
    logger.addAppender(appender);
    logger.setLevel(Level.DEBUG);
    wiremock().resetRequests();
    SqlCapture.start();
    try {
      assertResponse(request, detail);
      List<String> hibernate = SqlCapture.statements();
      List<String> jdbcStatements =
          appender.list.stream()
              .filter(event -> event.getThreadName().equals(Thread.currentThread().getName()))
              .map(ILoggingEvent::getFormattedMessage)
              .filter(message -> message.startsWith("Executing ") && message.contains("SQL"))
              .toList();
      int calls =
          wiremock().find(getRequestedFor(urlPathEqualTo("/internal/catalog/products"))).size();
      LOG.info(
          "S21 baseline {}: Hibernate SQL={}, JDBC SQL={}, catalog={}",
          label,
          hibernate.size(),
          jdbcStatements.size(),
          calls);
      hibernate.forEach(sql -> LOG.info("S21 {} Hibernate SQL: {}", label, sql));
      jdbcStatements.forEach(sql -> LOG.info("S21 {} JDBC SQL: {}", label, sql));
      assertThat(hibernate).hasSize(1).allMatch(sql -> sql.contains("user_account"));
      assertThat(jdbcStatements).isEmpty();
      assertThat(calls).isZero();
      assertThat(wiremock().getServeEvents()).isEmpty();
    } finally {
      SqlCapture.stop();
      logger.detachAppender(appender);
      logger.setLevel(previous);
      appender.stop();
    }
  }

  private void assertResponse(MockHttpServletRequestBuilder request, boolean detail)
      throws Exception {
    var result = mvc.perform(request).andExpect(status().isOk());
    if (detail) {
      result
          .andExpect(jsonPath("$.status").value("PAID"))
          .andExpect(jsonPath("$.lines[0].productName").value("Producto"))
          .andExpect(jsonPath("$.lines[0].quantity").value(3));
    } else {
      result.andExpect(jsonPath("$.length()").value(20));
    }
  }
}
