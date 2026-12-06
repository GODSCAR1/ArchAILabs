package com.codeja.master_acdc.inventory;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.codeja.master_acdc.IntegrationTest;
import com.codeja.master_acdc.inventory.domain.model.StockBalance;
import com.codeja.master_acdc.inventory.domain.port.CheckoutStock;
import jakarta.persistence.EntityManagerFactory;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.stream.IntStream;
import javax.sql.DataSource;
import org.hibernate.SessionFactory;
import org.hibernate.stat.Statistics;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.dao.TransientDataAccessException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

class InventoryCheckoutPersistenceIT extends IntegrationTest {
  @Autowired private CheckoutStock stock;
  @Autowired private JdbcTemplate jdbc;
  @Autowired private DataSource dataSource;
  @Autowired private PlatformTransactionManager manager;
  @Autowired private EntityManagerFactory entityManagerFactory;

  @Test
  @DisplayName("Un saldo sin cambio no incrementa versión ni registra evento")
  void should_keep_version_when_balance_does_not_change() {
    UUID productId = UUID.randomUUID();
    insert(productId, 7, 4);

    inTransaction(() -> stock.saveAll(List.of(new StockBalance(productId, 7))));

    assertThat(version(productId)).isEqualTo(4);
    assertThat(eventCount(productId)).isZero();
  }

  @Test
  @DisplayName("Un saldo cambiado incrementa versión y registra su evento")
  void should_increment_version_and_record_event_when_balance_changes() {
    UUID productId = UUID.randomUUID();
    insert(productId, 7, 4);

    inTransaction(() -> stock.saveAll(List.of(new StockBalance(productId, 3))));

    assertThat(available(productId)).isEqualTo(3);
    assertThat(version(productId)).isEqualTo(5);
    Map<String, Object> event =
        jdbc.queryForMap(
            """
            select product_id, stock_version, message::text as message
            from inventory_stock_outbox where product_id = ?
            """,
            productId);
    assertThat(event.get("stock_version")).isEqualTo(5L);
    var message =
        tools.jackson.databind.json.JsonMapper.builder()
            .build()
            .readTree(event.get("message").toString());
    assertThat(message.path("payload").path("available").asInt()).isEqualTo(3);
    assertThat(message.path("stockVersion").asLong()).isEqualTo(5);
  }

  @Test
  @DisplayName("El lote se lee una vez y se escribe en batch, sin búsquedas por elemento")
  void should_use_a_constant_number_of_statements_when_many_balances_change() {
    List<UUID> products = new ArrayList<>();
    IntStream.range(0, 60)
        .forEach(
            index -> {
              UUID productId = UUID.randomUUID();
              products.add(productId);
              insert(productId, 10, 1);
            });
    Statistics statistics = entityManagerFactory.unwrap(SessionFactory.class).getStatistics();
    statistics.clear();

    inTransaction(
        () -> {
          Map<UUID, StockBalance> balances = stock.findForUpdate(products);
          stock.saveAll(
              balances.values().stream()
                  .map(balance -> new StockBalance(balance.productId(), 5))
                  .toList());
        });

    assertThat(statistics.getPrepareStatementCount()).isLessThanOrEqualTo(4);
    assertThat(statistics.getQueryExecutionCount()).isLessThanOrEqualTo(2);
    assertThat(statistics.getEntityLoadCount()).isGreaterThanOrEqualTo(60);
    assertThat(jdbc.queryForObject("select count(*) from inventory_stock_outbox", Integer.class))
        .isEqualTo(60);
  }

  @Test
  @DisplayName("La lectura bloqueada abandona como infraestructura cuando la fila está bloqueada")
  void should_fail_as_infrastructure_when_balance_is_locked() throws Exception {
    UUID productId = UUID.randomUUID();
    insert(productId, 10, 1);
    try (var connection = dataSource.getConnection()) {
      connection.setAutoCommit(false);
      try (var statement =
          connection.prepareStatement(
              "select product_id from stock where product_id = ? for update")) {
        statement.setObject(1, productId);
        boolean found = statement.executeQuery().next();
        assertThat(found).isTrue();
      }
      assertThatThrownBy(() -> inTransaction(() -> stock.findForUpdate(List.of(productId))))
          .isInstanceOf(TransientDataAccessException.class);
      connection.rollback();
    }
  }

  private void inTransaction(Runnable action) {
    new TransactionTemplate(manager).executeWithoutResult(status -> action.run());
  }

  private void insert(UUID productId, int available, long version) {
    jdbc.update(
        "insert into stock (product_id, available, stock_version) values (?, ?, ?)",
        productId,
        available,
        version);
  }

  private int available(UUID productId) {
    return jdbc.queryForObject(
        "select available from stock where product_id = ?", Integer.class, productId);
  }

  private long version(UUID productId) {
    return jdbc.queryForObject(
        "select stock_version from stock where product_id = ?", Long.class, productId);
  }

  private int eventCount(UUID productId) {
    return jdbc.queryForObject(
        "select count(*) from inventory_stock_outbox where product_id = ?",
        Integer.class,
        productId);
  }
}
