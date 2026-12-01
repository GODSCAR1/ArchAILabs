package com.codeja.master_acdc.inventory;

import static com.github.tomakehurst.wiremock.client.WireMock.aResponse;
import static com.github.tomakehurst.wiremock.client.WireMock.put;
import static com.github.tomakehurst.wiremock.client.WireMock.urlEqualTo;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.codeja.master_acdc.IntegrationTest;
import com.codeja.master_acdc.inventory.api.StockProjection;
import com.codeja.master_acdc.inventory.infrastructure.adapters.out.persistence.StockReconciliationJob;
import com.codeja.master_acdc.ordering.infrastructure.adapters.out.persistence.OrderConfirmationRelay;
import java.util.UUID;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.web.client.RestClientException;

@ExtendWith(OutputCaptureExtension.class)
class StockPublicationLoggingIT extends IntegrationTest {
  @Autowired private JdbcTemplate jdbc;
  @Autowired private StockProjection projection;
  @Autowired private PlatformTransactionManager manager;
  @Autowired private StockReconciliationJob job;
  private final UUID order = UUID.randomUUID();
  private final UUID product = UUID.randomUUID();

  @AfterEach
  void cleanFixtures() {
    jdbc.update("delete from order_confirmation_outbox where order_id = ?", order);
    jdbc.update("delete from orders where id = ?", order);
    jdbc.update("delete from stock where product_id = ?", product);
  }

  @Test
  @DisplayName("Fallos de publicación de stock no registran el cuerpo remoto")
  void should_log_only_status_and_type_when_stock_publication_fails(CapturedOutput output) {
    prepare(order);
    var relay = new OrderConfirmationRelay(jdbc, projection, new TransactionTemplate(manager));
    for (int code : new int[] {400, 500}) {
      String type = "https://api.master-acdc.dev/problems/stock-error-" + code;
      wiremock()
          .register(
              put(urlEqualTo("/internal/catalog/stock"))
                  .atPriority(1)
                  .willReturn(
                      aResponse()
                          .withStatus(code)
                          .withHeader("Content-Type", "application/problem+json")
                          .withBody(
                              "{\"type\":\"" + type + "\",\"detail\":\"private-stock-marker\"}")));
      assertThatThrownBy(relay::processOne)
          .isInstanceOf(RestClientException.class)
          .hasMessageNotContaining("private-stock-marker");
      assertThatThrownBy(job::synchronizeStock)
          .isInstanceOf(RestClientException.class)
          .hasMessageNotContaining("private-stock-marker");
      assertThat(output).contains("HTTP " + code, type).doesNotContain("private-stock-marker");
      assertThat(output.toString().split(type, -1)).hasSizeGreaterThanOrEqualTo(3);
    }
    assertThat(
            jdbc.queryForObject(
                "select processed_at is null from order_confirmation_outbox where order_id = ?",
                Boolean.class,
                order))
        .isTrue();
  }

  private void prepare(UUID order) {
    jdbc.update(
        "insert into orders (id, customer_id, status) values (?, ?, 'PAID')",
        order,
        UUID.randomUUID());
    jdbc.update("insert into stock (product_id, available) values (?, 8)", product);
    jdbc.update(
        """
        insert into order_confirmation_outbox (id, order_id, product_ids)
        values (?, ?, array[?]::uuid[])
        """,
        UUID.randomUUID(),
        order,
        product);
  }
}
