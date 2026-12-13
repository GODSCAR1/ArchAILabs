package com.codeja.master_acdc.ordering.infrastructure.adapters.out.messaging;

import com.codeja.master_acdc.ordering.infrastructure.tracing.TraceContext;
import java.util.List;
import java.util.UUID;
import org.jspecify.annotations.Nullable;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.kafka.core.KafkaTemplate;
import org.springframework.kafka.core.ProducerFactory;
import org.springframework.transaction.support.TransactionTemplate;
import tools.jackson.databind.DeserializationFeature;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * Publica {@code checkout_command_outbox} en el topic de cada participante con clave {@code
 * sagaId}. Mantiene el bloqueo durante el envío, espera la confirmación y marca la fila en la misma
 * transacción; no adelanta un comando anterior pendiente de la misma SAGA.
 */
public final class CheckoutCommandKafkaRelay {
  private static final int MAX_BATCH = 100;
  private static final JsonMapper JSON =
      JsonMapper.builder().enable(DeserializationFeature.USE_BIG_DECIMAL_FOR_FLOATS).build();
  private final JdbcTemplate jdbc;
  private final TransactionTemplate transactions;
  private final KafkaTemplate<Object, Object> kafka;
  private final TraceContext trace;

  public CheckoutCommandKafkaRelay(
      JdbcTemplate jdbc,
      TransactionTemplate transactions,
      ProducerFactory<Object, Object> producerFactory,
      TraceContext trace) {
    this.jdbc = jdbc;
    this.transactions = transactions;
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
        select pending.id, pending.saga_id, pending.topic, pending.message::text as message,
               pending.traceparent
        from checkout_command_outbox pending
        where pending.published_at is null
          and not exists (
            select 1 from checkout_command_outbox previous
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
                row.getString("topic"),
                JSON.readTree(row.getString("message")),
                row.getString("traceparent")),
        MAX_BATCH);
  }

  private void send(Pending pending) {
    try {
      kafka.send(pending.topic(), pending.sagaId().toString(), pending.message()).get();
    } catch (InterruptedException interrupted) {
      Thread.currentThread().interrupt();
      throw new IllegalStateException(
          "Interrupted while publishing a checkout command", interrupted);
    } catch (java.util.concurrent.ExecutionException failure) {
      throw new IllegalStateException("Could not publish a checkout command", failure);
    }
  }

  private void markPublished(long id) {
    int updated =
        jdbc.update(
            """
            update checkout_command_outbox set published_at = now()
            where id = ? and published_at is null
            """,
            id);
    if (updated == 0) {
      throw new IllegalStateException("Checkout command pending row disappeared while publishing");
    }
  }

  private record Pending(
      long id, UUID sagaId, String topic, JsonNode message, @Nullable String traceparent) {}
}
