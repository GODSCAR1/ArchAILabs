package com.codeja.master_acdc.ordering;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.argThat;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.spy;

import com.codeja.master_acdc.ordering.domain.model.Order;
import com.codeja.master_acdc.ordering.domain.model.OrderLine;
import com.codeja.master_acdc.ordering.infrastructure.adapters.out.messaging.CheckoutCommandKafkaRelay;
import com.codeja.master_acdc.ordering.infrastructure.tracing.TraceContext;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.kafka.core.ProducerFactory;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

class CheckoutCommandRelayIT extends CheckoutSupport {
  private static final UUID PRODUCT = UUID.fromString("11111111-1111-1111-1111-111111111111");

  @Autowired
  @Qualifier("checkoutCommandProducerFactory") private ProducerFactory<Object, Object> producerFactory;

  @Autowired private PlatformTransactionManager manager;

  @Test
  @DisplayName("Relays concurrentes no adelantan comandos de una SAGA")
  void should_not_advance_later_command_when_earlier_is_pending() throws Exception {
    UUID saga = newSaga();
    insertCommand(saga, "CapturePayment");
    insertCommand(saga, "RefundPayment");
    CheckoutCommandKafkaRelay first = relay(producerFactory);
    CheckoutCommandKafkaRelay second = relay(producerFactory);

    ExecutorService pool = Executors.newFixedThreadPool(2);
    try {
      Future<?> one = pool.submit(first::publishPending);
      Future<?> two = pool.submit(second::publishPending);
      one.get();
      two.get();
    } finally {
      pool.shutdownNow();
    }
    while (pendingCommands() > 0) {
      first.publishPending();
    }

    List<String> sent = kafkaClient().commands(CheckoutKafka.PAYMENTS_COMMANDS, saga, 2);
    assertThat(sent)
        .extracting(
            json ->
                tools.jackson.databind.json.JsonMapper.builder()
                    .build()
                    .readTree(json)
                    .path("type")
                    .asText())
        .containsExactly("CapturePayment", "RefundPayment");
  }

  @Test
  @DisplayName("Fallo de envío o marcado conserva la identidad")
  void should_resend_with_same_identity_when_marking_after_ack_fails() {
    UUID saga = newSaga();
    insertCommand(saga, "CapturePayment");
    String eventId =
        jdbc.queryForObject(
            "select event_id::text from checkout_command_outbox where saga_id = ?",
            String.class,
            saga);
    JdbcTemplate failing = spy(jdbc);
    doThrow(new IllegalStateException("mark failed"))
        .when(failing)
        .update(
            argThat(sql -> sql.contains("update checkout_command_outbox set published_at")),
            any(Object[].class));

    assertThatThrownBy(() -> relay(failing).publishPending())
        .isInstanceOf(IllegalStateException.class);
    assertThat(pendingCommands()).isEqualTo(1);

    relay(producerFactory).publishPending();

    List<String> sent = kafkaClient().commands(CheckoutKafka.PAYMENTS_COMMANDS, saga, 2);
    assertThat(sent)
        .allSatisfy(
            json ->
                assertThat(
                        tools.jackson.databind.json.JsonMapper.builder()
                            .build()
                            .readTree(json)
                            .path("eventId")
                            .asText())
                    .isEqualTo(eventId));
    assertThat(pendingCommands()).isZero();
  }

  private CheckoutCommandKafkaRelay relay(ProducerFactory<Object, Object> factory) {
    return new CheckoutCommandKafkaRelay(
        jdbc, new TransactionTemplate(manager), factory, TraceContext.noop());
  }

  private void insertCommand(UUID sagaId, String type) {
    UUID eventId = UUID.randomUUID();
    jdbc.update(
        """
        insert into checkout_command_outbox
        (saga_id, event_id, occurred_at, topic, message)
        values (?, ?, now(), 'payments.checkout-commands', cast(? as jsonb))
        """,
        sagaId,
        eventId,
        """
        {"eventId":"%s","type":"%s","version":1,"occurredAt":"2026-12-05T10:15:30Z",
         "sagaId":"%s","orderId":"%s","payload":{}}
        """
            .formatted(eventId, type, sagaId, UUID.randomUUID()));
  }

  private CheckoutCommandKafkaRelay relay(JdbcTemplate template) {
    return new CheckoutCommandKafkaRelay(
        template, new TransactionTemplate(manager), producerFactory, TraceContext.noop());
  }

  private UUID newSaga() {
    Order order = pendingOrder(List.of(new OrderLine(PRODUCT, 2)));
    UUID saga = UUID.randomUUID();
    start(saga, order, "25.30");
    jdbc.update("delete from checkout_command_outbox where saga_id = ?", saga);
    return saga;
  }
}
