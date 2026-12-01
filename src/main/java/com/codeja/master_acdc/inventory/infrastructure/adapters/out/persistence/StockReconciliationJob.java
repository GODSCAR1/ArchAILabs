package com.codeja.master_acdc.inventory.infrastructure.adapters.out.persistence;

import com.codeja.master_acdc.inventory.api.StockProjection;
import java.util.List;
import java.util.UUID;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.scheduling.annotation.Scheduled;

public final class StockReconciliationJob {
  private static final int BATCH_SIZE = 100;
  private final JdbcTemplate jdbc;
  private final StockProjection projection;

  public StockReconciliationJob(JdbcTemplate jdbc, StockProjection projection) {
    this.jdbc = jdbc;
    this.projection = projection;
  }

  @Scheduled(
      fixedDelayString = "${catalog.stock-sync.interval:PT1M}",
      initialDelayString = "${catalog.stock-sync.initial-delay:PT0S}")
  public void synchronizeStock() {
    List<UUID> batch =
        jdbc.query(
            "select product_id from stock order by product_id limit ?",
            (row, index) -> row.getObject("product_id", UUID.class),
            BATCH_SIZE);
    while (!batch.isEmpty()) {
      projection.publish(batch);
      UUID last = batch.getLast();
      batch =
          jdbc.query(
              "select product_id from stock where product_id > ? order by product_id limit ?",
              (row, index) -> row.getObject("product_id", UUID.class),
              last,
              BATCH_SIZE);
    }
  }
}
