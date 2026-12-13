package com.codeja.master_acdc.inventory.infrastructure.adapters.out.messaging;

import com.codeja.master_acdc.inventory.infrastructure.tracing.TraceContext;
import java.util.List;
import java.util.UUID;
import org.jspecify.annotations.Nullable;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.kafka.core.KafkaTemplate;
import org.springframework.kafka.core.ProducerFactory;
import org.springframework.transaction.support.TransactionTemplate;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * Publica {@code inventory_checkout_outbox} en {@code ordering.checkout-replies} con clave {@code
 * sagaId}. Mantiene el bloqueo durante el envío, espera la confirmación y marca la fila en la misma
 * transacción; no adelanta una respuesta anterior pendiente de la misma compra.
 */
public final class InventoryCheckoutKafkaRelay {
  private static final int MAX_BATCH = 100;
  private static final JsonMapper JSON = JsonMapper.builder().build();
  private final JdbcTemplate jdbc;
  private final TransactionTemplate transactions;
  private final KafkaTemplate<Object, Object> kafka;
  private final String topic;
  private final TraceContext trace;

  public InventoryCheckoutKafkaRelay(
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
            markPublished(pending.id());
          });
    }
  }

  private List<Pending> claim() {
    return jdbc.query(
        """
        select pending.id, pending.saga_id, pending.message::text as message, pending.traceparent
        from inventory_checkout_outbox pending
        where pending.published_at is null
          and not exists (
            select 1 from inventory_checkout_outbox previous
            where previous.saga_id = pending.saga_id
              and previous.published_at is null
              and previous.id < pending.id)
        order by pending.saga_id, pending.id
        limit ?
        for update skip locked
        """,
        (row, index) ->
            new Pending(
                row.getLong("id"),
                row.getObject("saga_id", UUID.class),
                JSON.readTree(row.getString("message")),
                row.getString("traceparent")),
        MAX_BATCH);
  }

  private void send(Pending pending) {
    try {
      kafka.send(topic, pending.sagaId().toString(), pending.message()).get();
    } catch (InterruptedException interrupted) {
      Thread.currentThread().interrupt();
      throw new IllegalStateException("Interrupted while publishing a checkout reply", interrupted);
    } catch (java.util.concurrent.ExecutionException failure) {
      throw new IllegalStateException("Could not publish a checkout reply", failure);
    }
  }

  private void markPublished(long id) {
    int updated =
        jdbc.update(
            """
            update inventory_checkout_outbox set published_at = now()
            where id = ? and published_at is null
            """,
            id);
    if (updated == 0) {
      throw new IllegalStateException("Checkout reply pending row disappeared while publishing");
    }
  }

  private record Pending(long id, UUID sagaId, JsonNode message, @Nullable String traceparent) {}
}
