package com.codeja.master_acdc.payments.infrastructure.adapters.out.messaging;

import java.util.List;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.kafka.core.KafkaTemplate;
import org.springframework.kafka.core.ProducerFactory;
import org.springframework.transaction.support.TransactionTemplate;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * Publica el outbox de respuestas de Pagos manteniendo la transacción y el bloqueo durante el
 * envío. Excluye una respuesta mientras exista otra pendiente anterior de la misma saga.
 */
public final class PaymentRepliesKafkaRelay {
  private static final int MAX_BATCH = 100;
  private static final JsonMapper JSON = JsonMapper.builder().build();
  private final JdbcTemplate jdbc;
  private final TransactionTemplate transactions;
  private final KafkaTemplate<Object, Object> kafka;
  private final String topic;

  public PaymentRepliesKafkaRelay(
      JdbcTemplate jdbc,
      TransactionTemplate transactions,
      ProducerFactory<Object, Object> producerFactory,
      String topic) {
    this(jdbc, transactions, new KafkaTemplate<>(producerFactory), topic);
  }

  PaymentRepliesKafkaRelay(
      JdbcTemplate jdbc,
      TransactionTemplate transactions,
      KafkaTemplate<Object, Object> kafka,
      String topic) {
    this.jdbc = jdbc;
    this.transactions = transactions;
    this.topic = topic;
    this.kafka = kafka;
  }

  public void publishPending() {
    transactions.executeWithoutResult(status -> publishInTransaction());
  }

  private void publishInTransaction() {
    for (Pending pending : claim()) {
      send(pending);
      markPublished(pending.id());
    }
  }

  private List<Pending> claim() {
    return jdbc.query(
        """
        SELECT reply.id, reply.saga_id, reply.message::text AS message
        FROM payments.checkout_reply_outbox reply
        WHERE reply.published_at IS NULL
          AND NOT EXISTS (
            SELECT 1 FROM payments.checkout_reply_outbox previous
            WHERE previous.saga_id = reply.saga_id
              AND previous.published_at IS NULL
              AND previous.id < reply.id)
        ORDER BY reply.saga_id, reply.id
        LIMIT ?
        FOR UPDATE SKIP LOCKED
        """,
        (row, index) ->
            new Pending(
                row.getLong("id"),
                row.getString("saga_id"),
                JSON.readTree(row.getString("message"))),
        MAX_BATCH);
  }

  private void send(Pending pending) {
    try {
      kafka.send(topic, pending.sagaId(), pending.message()).get();
    } catch (InterruptedException interrupted) {
      Thread.currentThread().interrupt();
      throw new IllegalStateException("Interrupted while publishing a payment reply", interrupted);
    } catch (java.util.concurrent.ExecutionException failure) {
      throw new IllegalStateException("Could not publish a payment reply", failure);
    }
  }

  private void markPublished(long id) {
    jdbc.update(
        """
        UPDATE payments.checkout_reply_outbox
        SET published_at = now()
        WHERE id = ? AND published_at IS NULL
        """,
        id);
  }

  private record Pending(long id, String sagaId, JsonNode message) {}
}
