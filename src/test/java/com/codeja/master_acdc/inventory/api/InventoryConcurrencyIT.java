package com.codeja.master_acdc.inventory.api;

import static java.util.concurrent.TimeUnit.SECONDS;
import static org.assertj.core.api.Assertions.assertThat;

import com.codeja.master_acdc.inventory.InventoryReservationTestSupport;
import com.codeja.master_acdc.inventory.domain.event.StockReservationEvent;
import com.codeja.master_acdc.inventory.domain.model.StockLine;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.JdbcTemplate;

class InventoryConcurrencyIT extends InventoryReservationTestSupport {

  private static final String A_TEXT = "11111111-1111-1111-1111-111111111111";

  @Autowired JdbcTemplate jdbcTemplate;

  @Test
  void should_allow_exactly_one_reservation_when_last_unit_contended() throws Exception {
    jdbcTemplate.update(
        "insert into stock (product_id, available) values (?, ?)", UUID.fromString(A_TEXT), 1);
    ExecutorService executor = Executors.newFixedThreadPool(2);
    CountDownLatch start = new CountDownLatch(1);
    Callable<StockReservationEvent> attempt =
        () -> {
          start.await();
          return reserve(List.of(line(A_TEXT, 1)));
        };

    try {
      Future<StockReservationEvent> first = executor.submit(attempt);
      Future<StockReservationEvent> second = executor.submit(attempt);
      start.countDown();

      List<StockReservationEvent> results =
          List.of(first.get(30, SECONDS), second.get(30, SECONDS));

      assertThat(results).filteredOn(InventoryReservationTestSupport::reserved).hasSize(1);
      assertThat(results)
          .filteredOn(result -> rejection(result) != null)
          .extracting(InventoryReservationTestSupport::rejection)
          .containsExactly("INSUFFICIENT_STOCK");
      assertThat(availableOf(A_TEXT)).isZero();
    } finally {
      executor.shutdownNow();
    }
  }

  private static StockLine line(String productId, int quantity) {
    return new StockLine(UUID.fromString(productId), quantity);
  }

  private int availableOf(String productId) {
    return jdbcTemplate.queryForObject(
        "select available from stock where product_id = ?",
        Integer.class,
        UUID.fromString(productId));
  }
}
