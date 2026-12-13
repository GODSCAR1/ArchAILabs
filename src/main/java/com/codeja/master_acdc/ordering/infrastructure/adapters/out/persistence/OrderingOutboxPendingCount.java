package com.codeja.master_acdc.ordering.infrastructure.adapters.out.persistence;

import java.util.function.LongSupplier;
import org.springframework.jdbc.core.JdbcTemplate;

/** Pendientes de los dos outboxes que publica el proceso de Pedidos. */
public final class OrderingOutboxPendingCount implements LongSupplier {
  private static final String PENDING =
      """
      select (select count(*) from outbox_event
              where message is not null and published_at is null)
           + (select count(*) from checkout_command_outbox
              where published_at is null)
      """;

  private final JdbcTemplate jdbc;

  public OrderingOutboxPendingCount(JdbcTemplate jdbc) {
    this.jdbc = jdbc;
  }

  @Override
  public long getAsLong() {
    Long pending = jdbc.queryForObject(PENDING, Long.class);
    return pending == null ? 0L : pending;
  }
}
