package com.codeja.master_acdc.inventory.infrastructure.adapters.out.messaging;

import com.codeja.master_acdc.inventory.infrastructure.tracing.TraceContext;
import java.util.List;
import org.jspecify.annotations.Nullable;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.kafka.core.KafkaTemplate;
import org.springframework.kafka.core.ProducerFactory;
import org.springframework.transaction.support.TransactionTemplate;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * Publica el outbox de saldos de Inventario en {@code inventory.stock-levels}. Mantiene el bloqueo
 * durante el envío y espera la confirmación del broker antes de marcar la fila como publicada (ADR
 * 0020). Entrega al menos una vez con identidad estable.
 */
public final class InventoryStockKafkaRelay {
  private static final int MAX_BATCH = 100;
  private static final JsonMapper JSON = JsonMapper.builder().build();
  private final JdbcTemplate jdbc;
  private final TransactionTemplate transactions;
  private final KafkaTemplate<Object, Object> kafka;
  private final String topic;
  private final TraceContext trace;

  public InventoryStockKafkaRelay(
      JdbcTemplate jdbc,
      TransactionTemplate transactions,
      ProducerFactory<Object, Object> producerFactory,
      String topic,
      TraceContext trace) {
    this.jdbc = jdbc;
    this.transactions = transactions;
    this.topic = topic;
    this.trace = trace;
    this.kafka = new KafkaTemplate<>(producerFactory);
    this.kafka.setObservationRegistry(trace.observations());
    this.kafka.setObservationEnabled(true);
  }

  public void publishPending() {
    transactions.executeWithoutResult(status -> publishInTransaction());
  }

  private void publishInTransaction() {
    for (Pending pending : claim()) {
      trace.inScope(
          pending.traceparent(),
          () -> {
            send(pending);
            markPublished(pending);
          });
    }
  }

  private List<Pending> claim() {
    return jdbc.query(
        """
        select pending.product_id, pending.stock_version, pending.message::text as message,
               pending.traceparent
        from inventory_stock_outbox pending
        where pending.published_at is null
          and not exists (
            select 1 from inventory_stock_outbox previous
            where previous.product_id = pending.product_id
              and previous.published_at is null
              and previous.stock_version < pending.stock_version)
        order by pending.product_id, pending.stock_version
        limit ?
        for update skip locked
        """,
        (row, index) ->
            new Pending(
                row.getObject("product_id", java.util.UUID.class),
                row.getLong("stock_version"),
                JSON.readTree(row.getString("message")),
                row.getString("traceparent")),
        MAX_BATCH);
  }

  private void send(Pending pending) {
    try {
      kafka.send(topic, pending.productId().toString(), pending.message()).get();
    } catch (InterruptedException interrupted) {
      Thread.currentThread().interrupt();
      throw new IllegalStateException("Interrupted while publishing a stock level", interrupted);
    } catch (java.util.concurrent.ExecutionException failure) {
      throw new IllegalStateException("Could not publish a stock level", failure);
    }
  }

  private void markPublished(Pending pending) {
    int updated =
        jdbc.update(
            """
            update inventory_stock_outbox set published_at = now()
            where product_id = ? and stock_version = ? and published_at is null
            """,
            pending.productId(),
            pending.stockVersion());
    if (updated == 0) {
      throw new IllegalStateException("Stock level pending row disappeared while publishing");
    }
  }

  private record Pending(
      java.util.UUID productId,
      long stockVersion,
      JsonNode message,
      @Nullable String traceparent) {}
}
