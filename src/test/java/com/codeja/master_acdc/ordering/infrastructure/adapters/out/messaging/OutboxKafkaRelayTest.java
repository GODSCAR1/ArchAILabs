package com.codeja.master_acdc.ordering.infrastructure.adapters.out.messaging;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.contains;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.codeja.master_acdc.ordering.infrastructure.tracing.TraceContext;
import java.sql.ResultSet;
import java.util.List;
import java.util.Map;
import java.util.function.Consumer;
import org.apache.kafka.clients.producer.MockProducer;
import org.apache.kafka.clients.producer.Producer;
import org.apache.kafka.common.serialization.Serializer;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.kafka.core.DefaultKafkaProducerFactory;
import org.springframework.kafka.core.ProducerFactory;
import org.springframework.transaction.TransactionStatus;
import org.springframework.transaction.support.TransactionTemplate;
import tools.jackson.databind.JsonNode;

class OutboxKafkaRelayTest {
  private static final String TOPIC = "ordering.order-events";
  private static final String MESSAGE =
      "{\"eventId\":\"0b8f6c1e-6f0a-4f43-9d0c-2a1f4f1f6a55\","
          + "\"type\":\"OrderConfirmed\",\"version\":1,"
          + "\"occurredAt\":\"2026-12-03T10:00:00Z\","
          + "\"orderId\":\"1f0a0fbb-2f6a-4b6e-9b42-6f6c2b8f5c11\","
          + "\"aggregateVersion\":3,\"payload\":{}}";
  private static final String ORDER_ID = "1f0a0fbb-2f6a-4b6e-9b42-6f6c2b8f5c11";
  private static final Serializer<Object> BYTES =
      (topic, data) ->
          data == null ? null : data.toString().getBytes(java.nio.charset.StandardCharsets.UTF_8);
  private final JdbcTemplate jdbc = mock(JdbcTemplate.class);
  private final TransactionTemplate transactions = mock(TransactionTemplate.class);
  private final MockProducer<Object, Object> producer =
      new MockProducer<>(true, null, BYTES, BYTES);
  private final OutboxKafkaRelay relay =
      new OutboxKafkaRelay(jdbc, transactions, factory(producer), TOPIC, TraceContext.noop());

  @BeforeEach
  void run_transaction_callback() {
    org.mockito.Mockito.doAnswer(
            call -> {
              Consumer<TransactionStatus> callback = call.getArgument(0);
              callback.accept(null);
              return null;
            })
        .when(transactions)
        .executeWithoutResult(any());
  }

  @Test
  void should_publish_with_order_key_and_mark_published_when_event_is_pending() {
    givenPendingEvent(10L, MESSAGE);

    relay.publishPending();

    assertThat(producer.history()).hasSize(1);
    var record = producer.history().getFirst();
    assertThat(record.topic()).isEqualTo(TOPIC);
    assertThat(record.key()).isEqualTo(ORDER_ID);
    assertThat(((JsonNode) record.value()).path("type").asText()).isEqualTo("OrderConfirmed");
    verify(jdbc).update(contains("update outbox_event set published_at = now()"), eq(10L));
  }

  @Test
  void should_exclude_later_versions_when_claiming_pending_events() {
    givenPendingEvent(10L, MESSAGE);

    relay.publishPending();

    var sql = ArgumentCaptor.forClass(String.class);
    verify(jdbc).query(sql.capture(), any(RowMapper.class), any());
    assertThat(sql.getValue())
        .contains("previous.message is not null")
        .contains("previous.published_at is null")
        .contains("previous.aggregate_version < e.aggregate_version")
        .contains("for update skip locked");
  }

  private void givenPendingEvent(long id, String message) {
    when(jdbc.query(contains("from outbox_event"), any(RowMapper.class), any()))
        .thenAnswer(
            call -> {
              RowMapper<?> mapper = call.getArgument(1);
              ResultSet row = mock(ResultSet.class);
              when(row.getLong("id")).thenReturn(id);
              when(row.getString("aggregate_id")).thenReturn(ORDER_ID);
              when(row.getString("message")).thenReturn(message);
              return List.of(mapper.mapRow(row, 0));
            });
  }

  private static ProducerFactory<Object, Object> factory(MockProducer<Object, Object> producer) {
    return new DefaultKafkaProducerFactory<>(Map.of("bootstrap.servers", "localhost:9092")) {
      @Override
      public Producer<Object, Object> createProducer() {
        return producer;
      }
    };
  }
}
