package com.codeja.master_acdc.inventory;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.codeja.master_acdc.IntegrationTest;
import com.codeja.master_acdc.inventory.application.port.ReserveCheckoutStockCommand;
import com.codeja.master_acdc.inventory.application.port.ReserveCheckoutStockUseCase;
import com.codeja.master_acdc.inventory.domain.model.StockLine;
import com.codeja.master_acdc.inventory.domain.port.StockReservations;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import javax.sql.DataSource;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.dao.TransientDataAccessException;
import org.springframework.jdbc.core.JdbcTemplate;

class InventoryCheckoutConcurrencyIT extends IntegrationTest {
  private static final UUID A = UUID.fromString("11111111-1111-1111-1111-111111111111");

  @Autowired private ReserveCheckoutStockUseCase reserve;
  @Autowired private StockReservations reservations;
  @Autowired private JdbcTemplate jdbc;
  @Autowired private DataSource dataSource;

  @Test
  @DisplayName("Comandos concurrentes no duplican efectos")
  void should_apply_single_effect_when_same_saga_commands_run_concurrently() throws Exception {
    insert(A, 10);
    UUID sagaId = UUID.randomUUID();
    UUID orderId = UUID.randomUUID();
    ReserveCheckoutStockCommand command =
        new ReserveCheckoutStockCommand(sagaId, orderId, lines(A, 3));

    runConcurrently(() -> reserve.reserve(command), () -> reserve.reserve(command));

    assertThat(available(A)).isEqualTo(7);
    assertThat(version(A)).isEqualTo(2);
    assertThat(reservationCount(sagaId)).isEqualTo(1);
    assertThat(replies(sagaId)).isEqualTo(2);
    assertThat(stockEvents()).isEqualTo(1);
  }

  @Test
  @DisplayName("Compras concurrentes respetan el saldo disponible")
  void should_confirm_only_one_reservation_when_purchases_compete_for_last_units()
      throws Exception {
    insert(A, 3);
    UUID firstSaga = UUID.randomUUID();
    UUID secondSaga = UUID.randomUUID();

    List<String> results =
        runConcurrently(
            () ->
                reserve
                    .reserve(
                        new ReserveCheckoutStockCommand(firstSaga, UUID.randomUUID(), lines(A, 3)))
                    .toString(),
            () ->
                reserve
                    .reserve(
                        new ReserveCheckoutStockCommand(secondSaga, UUID.randomUUID(), lines(A, 3)))
                    .toString());

    assertThat(results).filteredOn(result -> result.contains("StockReserved")).hasSize(1);
    assertThat(results).filteredOn(result -> result.contains("StockRejected")).hasSize(1);
    assertThat(available(A)).isZero();
    assertThat(stockEvents()).isEqualTo(1);
    assertThat(
            jdbc.queryForObject(
                "select count(*) from stock_reservation where state = 'ACTIVE'", Integer.class))
        .isEqualTo(1);
    assertThat(
            jdbc.queryForObject(
                "select count(*) from stock_reservation where state = 'REJECTED'", Integer.class))
        .isEqualTo(1);
  }

  @Test
  @DisplayName("Un timeout de bloqueo se traduce como infraestructura, no como rechazo")
  void should_translate_lock_timeout_as_infrastructure_when_saga_is_locked() throws Exception {
    insert(A, 10);
    UUID sagaId = UUID.randomUUID();
    try (var connection = dataSource.getConnection()) {
      connection.setAutoCommit(false);
      try (var statement =
          connection.prepareStatement("select pg_advisory_xact_lock(hashtextextended(?, 0))")) {
        statement.setString(1, sagaId.toString());
        statement.execute();
      }
      assertThatThrownBy(
              () ->
                  reserve.reserve(
                      new ReserveCheckoutStockCommand(sagaId, UUID.randomUUID(), lines(A, 3))))
          .isInstanceOf(TransientDataAccessException.class);
      assertThat(jdbc.queryForObject("select count(*) from stock_reservation", Integer.class))
          .isZero();
      assertThat(available(A)).isEqualTo(10);
      connection.rollback();
    }

    assertThat(
            reserve.reserve(
                new ReserveCheckoutStockCommand(sagaId, UUID.randomUUID(), lines(A, 3))))
        .isNotNull();
    assertThat(available(A)).isEqualTo(7);
  }

  private List<String> runConcurrently(Callable<String> first, Callable<String> second)
      throws Exception {
    CountDownLatch ready = new CountDownLatch(2);
    CountDownLatch start = new CountDownLatch(1);
    try (ExecutorService executor = Executors.newFixedThreadPool(2)) {
      Future<String> one = executor.submit(barrier(ready, start, first));
      Future<String> two = executor.submit(barrier(ready, start, second));
      ready.await();
      start.countDown();
      return List.of(one.get(), two.get());
    }
  }

  private static Callable<String> barrier(
      CountDownLatch ready, CountDownLatch start, Callable<String> action) {
    return () -> {
      ready.countDown();
      start.await();
      return action.call();
    };
  }

  private void runConcurrently(Runnable first, Runnable second) throws Exception {
    runConcurrently(
        () -> {
          first.run();
          return "done";
        },
        () -> {
          second.run();
          return "done";
        });
  }

  private static List<StockLine> lines(UUID productId, int quantity) {
    return List.of(new StockLine(productId, quantity));
  }

  private void insert(UUID productId, int available) {
    jdbc.update(
        "insert into stock (product_id, available, stock_version) values (?, ?, 1)",
        productId,
        available);
  }

  private int available(UUID productId) {
    return jdbc.queryForObject(
        "select available from stock where product_id = ?", Integer.class, productId);
  }

  private long version(UUID productId) {
    return jdbc.queryForObject(
        "select stock_version from stock where product_id = ?", Long.class, productId);
  }

  private int reservationCount(UUID sagaId) {
    return jdbc.queryForObject(
        "select count(*) from stock_reservation where saga_id = ?", Integer.class, sagaId);
  }

  private int replies(UUID sagaId) {
    return jdbc.queryForObject(
        "select count(*) from inventory_checkout_outbox where saga_id = ?", Integer.class, sagaId);
  }

  private int stockEvents() {
    return jdbc.queryForObject("select count(*) from inventory_stock_outbox", Integer.class);
  }
}
