package com.codeja.master_acdc.inventory;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.codeja.master_acdc.IntegrationTest;
import com.codeja.master_acdc.inventory.api.StockProjection;
import com.codeja.master_acdc.inventory.domain.exception.StockRecordNotFoundException;
import com.codeja.master_acdc.inventory.infrastructure.adapters.out.persistence.StockRepositoryAdapter;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

class InventoryStockSnapshotIT extends IntegrationTest {
  private static final UUID A = UUID.fromString("11111111-1111-1111-1111-111111111111");

  @Autowired private StockProjection projection;
  @Autowired private StockRepositoryAdapter adapter;
  @Autowired private JdbcTemplate jdbc;
  @Autowired private PlatformTransactionManager transactions;

  @Test
  void should_keep_identity_when_the_same_snapshot_is_enqueued_twice() {
    insert(A, 5, 3);

    projection.publish(List.of(A));
    projection.publish(List.of(A));

    assertThat(outboxCount(A)).isEqualTo(1);
    assertThat(row(A)).containsEntry("stock_version", 3L).containsEntry("published_at", null);
  }

  @Test
  void should_re_enqueue_without_changing_identity_when_the_snapshot_was_published() {
    insert(A, 5, 3);
    UUID eventId = UUID.randomUUID();
    String message = message(A, 5, 3, eventId);
    jdbc.update(
        """
        insert into inventory_stock_outbox
        (product_id, stock_version, event_id, occurred_at, message, published_at)
        values (?, 3, ?, now(), cast(? as jsonb), now())
        """,
        A,
        eventId,
        message);

    projection.publish(List.of(A));

    Map<String, Object> row = row(A);
    assertThat(row).containsEntry("stock_version", 3L).containsEntry("published_at", null);
    assertThat(row.get("event_id")).isEqualTo(eventId);
    assertThat(row.get("message").toString()).contains(eventId.toString());
  }

  @Test
  void should_abort_when_a_requested_product_has_no_stock_row() {
    UUID missing = UUID.randomUUID();

    assertThatThrownBy(() -> projection.publish(List.of(missing)))
        .isInstanceOf(StockRecordNotFoundException.class);
    assertThat(outboxCount(missing)).isZero();
  }

  @Test
  void should_keep_the_latest_version_when_publish_races_with_a_reservation() throws Exception {
    insert(A, 10, 3);
    ExecutorService executor = Executors.newFixedThreadPool(2);
    try {
      CountDownLatch start = new CountDownLatch(1);
      Future<?> publish =
          executor.submit(
              () -> {
                start.await();
                projection.publish(List.of(A));
                return null;
              });
      Future<?> reserve =
          executor.submit(
              () -> {
                start.await();
                new TransactionTemplate(transactions)
                    .executeWithoutResult(status -> adapter.discountIfAvailable(A, 4));
                return null;
              });
      start.countDown();
      publish.get(10, TimeUnit.SECONDS);
      reserve.get(10, TimeUnit.SECONDS);
    } finally {
      executor.shutdownNow();
    }

    assertThat(stockVersion(A)).isEqualTo(4);
    assertThat(
            jdbc.queryForObject(
                """
                select count(*) from inventory_stock_outbox
                where product_id = ? and stock_version = 4
                """,
                Integer.class,
                A))
        .isEqualTo(1);
  }

  private void insert(UUID productId, int available, long version) {
    jdbc.update(
        "insert into stock (product_id, available, stock_version) values (?, ?, ?)",
        productId,
        available,
        version);
  }

  private Map<String, Object> row(UUID productId) {
    return jdbc.queryForMap(
        "select stock_version, event_id, message, published_at from inventory_stock_outbox where"
            + " product_id = ?",
        productId);
  }

  private long stockVersion(UUID productId) {
    return jdbc.queryForObject(
        "select stock_version from stock where product_id = ?", Long.class, productId);
  }

  private int outboxCount(UUID productId) {
    return jdbc.queryForObject(
        "select count(*) from inventory_stock_outbox where product_id = ?",
        Integer.class,
        productId);
  }

  private static String message(UUID productId, int available, long version, UUID eventId) {
    return """
    {"eventId":"%s","type":"StockLevelChanged","version":1,
     "occurredAt":"2026-12-03T10:15:30Z","productId":"%s","stockVersion":%d,
     "payload":{"available":%d}}
    """
        .formatted(eventId, productId, version, available);
  }
}
