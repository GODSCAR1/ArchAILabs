package com.codeja.master_acdc.inventory.infrastructure.adapters.out.persistence;

import com.codeja.master_acdc.inventory.api.StockProjection;
import com.codeja.master_acdc.inventory.domain.exception.StockRecordNotFoundException;
import com.codeja.master_acdc.inventory.infrastructure.tracing.TraceContext;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import org.springframework.jdbc.core.JdbcTemplate;

/**
 * Reenlista el saldo y la versión actuales de Inventario sin incrementar la versión (ADR 0020). La
 * transacción corta la abre {@code StockProjectionConfiguration}; este adaptador no usa la red.
 */
public final class StockOutboxProjectionAdapter implements StockProjection {
  private final JdbcTemplate jdbc;
  private final TraceContext trace;

  public StockOutboxProjectionAdapter(JdbcTemplate jdbc, TraceContext trace) {
    this.jdbc = jdbc;
    this.trace = trace;
  }

  @Override
  public void publish(List<UUID> productIds) {
    for (UUID productId : productIds.stream().distinct().sorted().toList()) {
      StockSnapshot snapshot = snapshotForUpdate(productId);
      enqueue(snapshot);
    }
  }

  private StockSnapshot snapshotForUpdate(UUID productId) {
    List<StockSnapshot> snapshots =
        jdbc.query(
            """
            select product_id, available, stock_version from stock
            where product_id = ? for update
            """,
            (row, index) ->
                new StockSnapshot(
                    row.getObject("product_id", UUID.class),
                    row.getInt("available"),
                    row.getLong("stock_version")),
            productId);
    if (snapshots.isEmpty()) {
      throw new StockRecordNotFoundException(productId);
    }
    return snapshots.getFirst();
  }

  private void enqueue(StockSnapshot snapshot) {
    UUID eventId = UUID.randomUUID();
    Instant occurredAt = Instant.now();
    String message =
        StockEventMessageMapper.toMessage(
            eventId,
            snapshot.productId(),
            snapshot.available(),
            snapshot.stockVersion(),
            occurredAt);
    jdbc.update(
        """
        insert into inventory_stock_outbox
        (product_id, stock_version, event_id, occurred_at, message, traceparent)
        values (?, ?, ?, ?, cast(? as jsonb), ?)
        on conflict (product_id, stock_version)
        do update set published_at = null, traceparent = excluded.traceparent
        """,
        snapshot.productId(),
        snapshot.stockVersion(),
        eventId,
        Timestamp.from(occurredAt),
        message,
        trace.capture());
  }

  private record StockSnapshot(UUID productId, int available, long stockVersion) {}
}
