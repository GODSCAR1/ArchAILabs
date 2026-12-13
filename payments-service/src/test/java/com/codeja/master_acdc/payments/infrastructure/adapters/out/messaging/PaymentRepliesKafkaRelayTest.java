package com.codeja.master_acdc.payments.infrastructure.adapters.out.messaging;

import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.contains;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.codeja.master_acdc.payments.infrastructure.tracing.TraceContext;
import java.sql.ResultSet;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.function.Consumer;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.kafka.core.KafkaTemplate;
import org.springframework.kafka.support.SendResult;
import org.springframework.transaction.support.TransactionTemplate;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

class PaymentRepliesKafkaRelayTest {
  private static final String TOPIC = "ordering.checkout-replies";
  private static final String SAGA = "713be12a-bf25-40d8-9297-309c3f670932";
  private static final JsonMapper JSON = JsonMapper.builder().build();
  private static final JsonNode MESSAGE =
      JSON.readTree(
          """
          {"eventId":"0c5d1f8e-2a4b-4c6d-8e0f-1a2b3c4d5e08",
           "type":"PaymentCaptured","version":1,
           "occurredAt":"2031-04-01T10:00:00Z","sagaId":"713be12a-bf25-40d8-9297-309c3f670932",
           "payload":{}}
          """);

  private final JdbcTemplate jdbc = mock(JdbcTemplate.class);
  private final TransactionTemplate transactions = mock(TransactionTemplate.class);
  private final KafkaTemplate<Object, Object> kafka = mock(KafkaTemplate.class);
  private final PaymentRepliesKafkaRelay relay =
      new PaymentRepliesKafkaRelay(jdbc, transactions, kafka, TraceContext.noop());

  @BeforeEach
  void runInsideTransaction() {
    doAnswer(
            invocation -> {
              invocation.getArgument(0, Consumer.class).accept(null);
              return null;
            })
        .when(transactions)
        .executeWithoutResult(any());
  }

  @Test
  @DisplayName("El relay envía con clave sagaId y marca la respuesta confirmada")
  void should_send_with_saga_key_and_mark_when_publish_is_confirmed() throws Exception {
    givenPendingRow(7L);
    when(kafka.send(TOPIC, SAGA, MESSAGE)).thenReturn(CompletableFuture.completedFuture(null));

    relay.publishPending();

    verify(kafka).send(TOPIC, SAGA, MESSAGE);
    verify(jdbc).update(contains("checkout_reply_outbox"), eq(7L));
  }

  @Test
  @DisplayName("Destino caído conserva la respuesta pendiente")
  void should_keep_reply_pending_when_send_fails() throws Exception {
    givenPendingRow(7L);
    when(kafka.send(TOPIC, SAGA, MESSAGE))
        .thenReturn(
            CompletableFuture.<SendResult<Object, Object>>failedFuture(
                new IllegalStateException("destination down")));

    assertThatThrownBy(relay::publishPending).isInstanceOf(IllegalStateException.class);

    verify(jdbc, never()).update(anyString(), eq(7L));
  }

  @Test
  @DisplayName("Un reenvío conserva el mensaje, su identidad y su fecha")
  void should_send_the_same_message_when_relay_runs_again() throws Exception {
    givenPendingRow(7L);
    when(kafka.send(TOPIC, SAGA, MESSAGE)).thenReturn(CompletableFuture.completedFuture(null));

    relay.publishPending();
    relay.publishPending();

    verify(kafka, times(2)).send(TOPIC, SAGA, MESSAGE);
  }

  private void givenPendingRow(long id) throws Exception {
    ResultSet row = mock(ResultSet.class);
    when(row.getLong("id")).thenReturn(id);
    when(row.getString("saga_id")).thenReturn(SAGA);
    when(row.getString("message")).thenReturn(JSON.writeValueAsString(MESSAGE));
    doAnswer(
            invocation -> {
              RowMapper<?> mapper = invocation.getArgument(1);
              return List.of(mapper.mapRow(row, 0));
            })
        .when(jdbc)
        .query(anyString(), any(RowMapper.class), any());
  }
}
