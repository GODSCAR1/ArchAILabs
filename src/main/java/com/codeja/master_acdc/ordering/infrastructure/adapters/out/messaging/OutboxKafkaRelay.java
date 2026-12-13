package com.codeja.master_acdc.ordering.infrastructure.adapters.out.messaging;

import com.codeja.master_acdc.ordering.infrastructure.tracing.TraceContext;
import java.util.List;
import org.jspecify.annotations.Nullable;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.kafka.core.KafkaTemplate;
import org.springframework.kafka.core.ProducerFactory;
import org.springframework.transaction.support.TransactionTemplate;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * Publica el outbox de pedidos en Kafka manteniendo la transacción y el bloqueo durante el envío.
 * Entrega al menos una vez: la identidad vive en el mensaje y se conserva en los reintentos.
 */
public final class OutboxKafkaRelay {
  private static final int MAX_BATCH = 100;
  private static final JsonMapper JSON = JsonMapper.builder().build();
  private final JdbcTemplate jdbc;
  private final TransactionTemplate transactions;
  private final KafkaTemplate<Object, Object> kafka;
  private final String topic;
  private final TraceContext trace;

  public OutboxKafkaRelay(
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
        select e.id, e.aggregate_id, e.message::text as message, e.traceparent
        from outbox_event e
        where e.message is not null and e.published_at is null
          and not exists (
            select 1 from outbox_event previous
            where previous.aggregate_id = e.aggregate_id
              and previous.message is not null
              and previous.published_at is null
              and (previous.aggregate_version < e.aggregate_version
                or (previous.aggregate_version = e.aggregate_version and previous.id < e.id)))
        order by e.aggregate_id, e.aggregate_version, e.id
        limit ?
        for update skip locked
        """,
        (row, index) ->
            new Pending(
                row.getLong("id"),
                row.getString("aggregate_id"),
                JSON.readTree(row.getString("message")),
                row.getString("traceparent")),
        MAX_BATCH);
  }

  private void send(Pending pending) {
    try {
      kafka.send(topic, pending.orderId(), pending.message()).get();
    } catch (InterruptedException interrupted) {
      Thread.currentThread().interrupt();
      throw new IllegalStateException("Interrupted while publishing an order event", interrupted);
    } catch (java.util.concurrent.ExecutionException failure) {
      throw new IllegalStateException("Could not publish an order event", failure);
    }
  }

  private void markPublished(long id) {
    jdbc.update(
        """
        update outbox_event set published_at = now() where id = ? and published_at is null
        """,
        id);
  }

  private record Pending(long id, String orderId, JsonNode message, @Nullable String traceparent) {}
}
