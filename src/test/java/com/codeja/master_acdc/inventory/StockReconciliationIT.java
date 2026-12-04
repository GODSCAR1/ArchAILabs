package com.codeja.master_acdc.inventory;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.codeja.master_acdc.IntegrationTest;
import com.codeja.master_acdc.inventory.api.StockProjection;
import com.codeja.master_acdc.inventory.infrastructure.adapters.out.messaging.InventoryStockKafkaRelay;
import com.codeja.master_acdc.inventory.infrastructure.adapters.out.persistence.StockReconciliationJob;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicBoolean;
import javax.sql.DataSource;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.core.env.Environment;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.scheduling.config.FixedDelayTask;
import org.springframework.scheduling.config.ScheduledTaskHolder;

/**
 * Lab S24 (ADR 0020): la reconciliación ya no llama a Catálogo por HTTP. Vuelve a encolar en
 * inventory_stock_outbox el saldo y la versión actuales de cada producto, por lotes de 100, sin
 * incrementar la versión; el relay de Inventario lo publica en inventory.stock-levels. Los cuatro
 * escenarios del guardián se conservan con sus nombres.
 */
class StockReconciliationIT extends IntegrationTest {
  @Autowired private StockProjection projection;
  @Autowired private InventoryStockKafkaRelay relay;
  @Autowired private JdbcTemplate jdbc;
  @Autowired private ScheduledTaskHolder tasks;
  @Autowired private Environment environment;
  @Autowired private DataSource dataSource;

  @Test
  @DisplayName("Actualización periódica de stock")
  void should_query_and_publish_by_batch_when_stock_exceeds_batch_size() {
    var ids = insertStock(101);
    var counting = new CountingJdbcTemplate(dataSource);
    var batches = new ArrayList<List<UUID>>();
    StockProjection recording =
        productIds -> {
          batches.add(List.copyOf(productIds));
          projection.publish(productIds);
        };

    new StockReconciliationJob(counting, recording).synchronizeStock();

    // Dos lotes (100 + 1) y la consulta vacía que termina el recorrido.
    assertThat(counting.queries).isEqualTo(3);
    assertThat(batches).extracting(List::size).containsExactly(100, 1);
    assertOnePendingSnapshotPerProduct(ids);
  }

  @Test
  @DisplayName("Reconciliación periódica recupera fallo")
  void should_publish_all_batches_when_reconciliation_recovers() {
    var ids = insertStock(101);
    var failFirstBatch = new AtomicBoolean(true);
    StockProjection failingOnce =
        productIds -> {
          if (failFirstBatch.getAndSet(false)) {
            throw new IllegalStateException("fallo simulado del primer lote");
          }
          projection.publish(productIds);
        };
    var reconciliation = new StockReconciliationJob(jdbc, failingOnce);

    assertThatThrownBy(reconciliation::synchronizeStock).isInstanceOf(IllegalStateException.class);
    assertThat(pendingRows()).isZero();

    reconciliation.synchronizeStock();

    assertOnePendingSnapshotPerProduct(ids);
    assertThat(jdbc.queryForObject("select count(*) from stock", Integer.class)).isEqualTo(101);
  }

  @Test
  @DisplayName("Inventario programa la reconciliación con el intervalo configurado")
  void should_schedule_reconciliation_when_sync_is_enabled() {
    assertThat(tasks.getScheduledTasks().stream().map(task -> task.getTask()))
        .filteredOn(task -> task.toString().endsWith("StockReconciliationJob.synchronizeStock"))
        .singleElement()
        .isInstanceOfSatisfying(
            FixedDelayTask.class,
            task -> {
              assertThat(task.getIntervalDuration())
                  .isEqualTo(
                      Duration.parse(
                          environment.getRequiredProperty("catalog.stock-sync.interval")));
              assertThat(task.getInitialDelayDuration())
                  .isEqualTo(
                      Duration.parse(
                          environment.getRequiredProperty("catalog.stock-sync.initial-delay")));
            });
  }

  @Test
  @DisplayName("El job de inventario publica el stock en cada ciclo")
  void should_publish_current_stock_when_scheduled_task_runs() {
    UUID id = UUID.randomUUID();
    jdbc.update("insert into stock (product_id, available) values (?, ?)", id, 5);
    var task =
        tasks.getScheduledTasks().stream()
            .map(scheduled -> scheduled.getTask())
            .filter(
                scheduled ->
                    scheduled.toString().endsWith("StockReconciliationJob.synchronizeStock"))
            .findFirst()
            .orElseThrow();

    task.getRunnable().run();
    relay.publishPending();
    assertThat(publishedAt(id)).isTrue();

    // El ciclo siguiente vuelve a encolar el mismo saldo con la misma versión: no crea otra.
    task.getRunnable().run();

    var rows =
        jdbc.queryForList(
            """
            select stock_version, message ->> 'productId' as product,
                   (message -> 'payload' ->> 'available')::int as available,
                   (message ->> 'stockVersion')::bigint as message_version, published_at
            from inventory_stock_outbox where product_id = ?
            """,
            id);
    assertThat(rows).hasSize(1);
    assertThat(rows.getFirst().get("product")).isEqualTo(id.toString());
    assertThat(rows.getFirst().get("available")).isEqualTo(5);
    assertThat(rows.getFirst().get("message_version"))
        .isEqualTo(rows.getFirst().get("stock_version"));
    assertThat(rows.getFirst().get("published_at")).isNull();
    assertThat(
            jdbc.queryForObject(
                "select available from stock where product_id = ?", Integer.class, id))
        .isEqualTo(5);
  }

  private List<UUID> insertStock(int count) {
    var ids = new ArrayList<UUID>();
    for (int i = 0; i < count; i++) {
      UUID id = UUID.randomUUID();
      ids.add(id);
      jdbc.update("insert into stock (product_id, available) values (?, ?)", id, i);
    }
    return ids;
  }

  private void assertOnePendingSnapshotPerProduct(List<UUID> ids) {
    assertThat(pendingRows()).isEqualTo(ids.size());
    assertThat(
            jdbc.queryForObject(
                """
                select count(*) from inventory_stock_outbox o join stock s using (product_id)
                where o.published_at is null
                  and o.stock_version = s.stock_version
                  and (o.message -> 'payload' ->> 'available')::int = s.available
                """,
                Integer.class))
        .isEqualTo(ids.size());
  }

  private int pendingRows() {
    Integer count =
        jdbc.queryForObject(
            "select count(*) from inventory_stock_outbox where published_at is null",
            Integer.class);
    return count == null ? 0 : count;
  }

  private boolean publishedAt(UUID id) {
    return Boolean.TRUE.equals(
        jdbc.queryForObject(
            "select published_at is not null from inventory_stock_outbox where product_id = ?",
            Boolean.class,
            id));
  }

  private static final class CountingJdbcTemplate extends JdbcTemplate {
    private int queries;

    CountingJdbcTemplate(DataSource dataSource) {
      super(dataSource);
    }

    @Override
    public <T> java.util.List<T> query(
        String sql, org.springframework.jdbc.core.RowMapper<T> rowMapper, Object... args) {
      queries++;
      return super.query(sql, rowMapper, args);
    }
  }
}
