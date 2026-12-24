package com.codeja.master_acdc.billing.infrastructure.adapters.out.persistence;

import java.util.function.LongSupplier;
import org.springframework.jdbc.core.JdbcTemplate;

/** Pendientes del outbox que publica el participante de Facturación. */
public final class BillingOutboxPendingCount implements LongSupplier {
  private static final String PENDING =
      "select count(*) from billing_checkout_outbox where published_at is null";

  private final JdbcTemplate jdbc;

  public BillingOutboxPendingCount(JdbcTemplate jdbc) {
    this.jdbc = jdbc;
  }

  @Override
  public long getAsLong() {
    Long pending = jdbc.queryForObject(PENDING, Long.class);
    return pending == null ? 0L : pending;
  }

  /** Pendientes de un pedido concreto. */
  public long pendingFor(String orderId) {
    Long pending =
        jdbc.queryForObject(
            "select count(*) from billing_checkout_outbox where published_at is null and order_id ="
                + " '"
                + orderId
                + "'",
            Long.class);
    return pending == null ? 0L : pending;
  }
}
