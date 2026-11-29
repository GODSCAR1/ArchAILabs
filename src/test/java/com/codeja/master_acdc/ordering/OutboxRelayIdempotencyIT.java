package com.codeja.master_acdc.ordering;

import static com.github.tomakehurst.wiremock.client.WireMock.aResponse;
import static com.github.tomakehurst.wiremock.client.WireMock.equalToJson;
import static com.github.tomakehurst.wiremock.client.WireMock.put;
import static com.github.tomakehurst.wiremock.client.WireMock.putRequestedFor;
import static com.github.tomakehurst.wiremock.client.WireMock.urlEqualTo;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.codeja.master_acdc.IntegrationTest;
import com.codeja.master_acdc.inventory.api.StockProjection;
import com.codeja.master_acdc.ordering.infrastructure.adapters.out.persistence.OrderConfirmationRelay;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.dao.DataAccessResourceFailureException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.web.client.RestClientException;

class OutboxRelayIdempotencyIT extends IntegrationTest {
  private final UUID order = UUID.randomUUID();
  private final UUID product = UUID.randomUUID();
  private final UUID event = UUID.randomUUID();
  @Autowired private JdbcTemplate jdbc;
  @Autowired private StockProjection projection;
  @Autowired private PlatformTransactionManager manager;

  @BeforeEach
  void seed_event() {
    jdbc.update(
        "insert into orders (id, customer_id, status) values (?, ?, 'PAID')",
        order,
        UUID.randomUUID());
    jdbc.update("insert into stock (product_id, available) values (?, 7)", product);
    jdbc.update(
        """
        insert into order_confirmation_outbox (id, order_id, product_ids)
        values (?, ?, array[?]::uuid[])
        """,
        event,
        order,
        product);
  }

  @Test
  @DisplayName("Confirmación repetida es idempotente")
  void should_keep_current_stock_when_event_is_processed_again() {
    stub(204);
    relay(projection).processOne();
    jdbc.update("update order_confirmation_outbox set processed_at = null where id = ?", event);
    relay(projection).processOne();
    assertPublished(2);
    assertThat(processed()).isTrue();
  }

  @Test
  @DisplayName("Fallo de proyección se recupera")
  void should_retry_when_projection_fails() {
    stub(204);
    StockProjection failing =
        ids -> {
          projection.publish(ids);
          throw new DataAccessResourceFailureException("projection failure");
        };
    assertThatThrownBy(() -> relay(failing).processOne())
        .isInstanceOf(DataAccessResourceFailureException.class);
    assertThat(processed()).isFalse();
    assertPublished(1);
    relay(projection).processOne();
    assertPublished(2);
    assertThat(processed()).isTrue();
  }

  @Test
  @DisplayName("Reintento de disponibilidad")
  void should_retry_availability_when_catalog_recovers() {
    stub(503);
    assertThatThrownBy(() -> relay(projection).processOne())
        .isInstanceOf(RestClientException.class);
    assertThat(processed()).isFalse();
    stub(204);
    relay(projection).processOne();
    assertPublished(2);
    assertThat(processed()).isTrue();
  }

  @Test
  @DisplayName("Publicaciones concurrentes son idempotentes")
  void should_publish_current_stock_when_two_relays_process_same_event() throws Exception {
    stub(204);
    CountDownLatch ready = new CountDownLatch(2);
    // ADR 0017 §4 permite duplicados y prohíbe mantener transacciones durante HTTP.
    StockProjection synchronizedProjection =
        ids -> {
          assertThat(TransactionSynchronizationManager.isActualTransactionActive()).isFalse();
          ready.countDown();
          try {
            assertThat(ready.await(5, TimeUnit.SECONDS)).isTrue();
          } catch (InterruptedException exception) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException(exception);
          }
          projection.publish(ids);
        };
    try (var executor = Executors.newFixedThreadPool(2)) {
      var first = executor.submit(() -> relay(synchronizedProjection).processOne());
      var second = executor.submit(() -> relay(synchronizedProjection).processOne());
      first.get(10, TimeUnit.SECONDS);
      second.get(10, TimeUnit.SECONDS);
    }
    assertPublished(2);
    assertThat(processed()).isTrue();
  }

  private OrderConfirmationRelay relay(StockProjection port) {
    return new OrderConfirmationRelay(jdbc, port, new TransactionTemplate(manager));
  }

  private void stub(int status) {
    wiremock()
        .register(
            put(urlEqualTo("/internal/catalog/stock"))
                .atPriority(1)
                .willReturn(aResponse().withStatus(status)));
  }

  private void assertPublished(int count) {
    var requests = wiremock().find(putRequestedFor(urlEqualTo("/internal/catalog/stock")));
    assertThat(requests).hasSizeGreaterThanOrEqualTo(count);
    wiremock()
        .verifyThat(
            requests.size(),
            putRequestedFor(urlEqualTo("/internal/catalog/stock"))
                .withRequestBody(
                    equalToJson("[{\"productId\":\"" + product + "\",\"available\":7}]")));
  }

  private boolean processed() {
    return Boolean.TRUE.equals(
        jdbc.queryForObject(
            "select processed_at is not null from order_confirmation_outbox where id = ?",
            Boolean.class,
            event));
  }
}
