package com.codeja.master_acdc.inventory.infrastructure.adapters.out.persistence;

import java.util.function.LongSupplier;
import org.springframework.jdbc.core.JdbcTemplate;

/** Pendientes de los dos outboxes que publica el participante de Inventario. */
public final class InventoryOutboxPendingCount implements LongSupplier {
  private static final String PENDING =
      """
      select (select count(*) from inventory_checkout_outbox where published_at is null)
           + (select count(*) from inventory_stock_outbox where published_at is null)
      """;

  private final JdbcTemplate jdbc;

  public InventoryOutboxPendingCount(JdbcTemplate jdbc) {
    this.jdbc = jdbc;
  }

  @Override
  public long getAsLong() {
    Long pending = jdbc.queryForObject(PENDING, Long.class);
    return pending == null ? 0L : pending;
  }
}
