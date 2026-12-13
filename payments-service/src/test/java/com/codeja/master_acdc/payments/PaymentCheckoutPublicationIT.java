package com.codeja.master_acdc.payments;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.reset;

import com.codeja.master_acdc.payments.infrastructure.adapters.out.messaging.PaymentRepliesKafkaRelay;
import com.codeja.master_acdc.payments.infrastructure.tracing.TraceContext;
import java.util.HashMap;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import org.apache.kafka.clients.producer.ProducerConfig;
import org.apache.kafka.common.serialization.StringSerializer;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.kafka.core.DefaultKafkaProducerFactory;
import org.springframework.kafka.support.serializer.JacksonJsonSerializer;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import tools.jackson.databind.json.JsonMapper;

class PaymentCheckoutPublicationIT extends PaymentCheckoutITSupport {
  private static final JsonMapper JSON = JsonMapper.builder().build();

  @Autowired private PlatformTransactionManager manager;

  @Test
  @DisplayName("Destino caído conserva la respuesta pendiente")
  void should_keep_reply_pending_when_destination_is_down() {
    UUID saga = UUID.randomUUID();
    try (PaymentCheckoutKafkaProbe probe = probe()) {
      var start = probe.endOffsets(PaymentCheckoutKafkaProbe.REPLIES);
      sendCapture(probe, saga);
      String eventId = pendingEventId(saga);
      assertThat(pendingReplies()).isEqualTo(1);

      PaymentRepliesKafkaRelay unreachable = unreachableRelay();
      assertThatThrownBy(unreachable::publishPending).isInstanceOf(RuntimeException.class);
      assertThat(pendingReplies()).isEqualTo(1);

      publishAllReplies();
      var replies = probe.read(PaymentCheckoutKafkaProbe.REPLIES, start, 1);

      assertReply(replies.get(0), "PaymentCaptured", saga);
      assertThat(JSON.readTree(replies.get(0).value()).path("eventId").asText()).isEqualTo(eventId);
      assertThat(pendingReplies()).isZero();
    }
  }

  @Test
  @DisplayName("Fallo posterior al envío permite reenviar la misma respuesta")
  void should_resend_the_same_reply_when_mark_is_lost_after_ack() {
    UUID saga = UUID.randomUUID();
    try (PaymentCheckoutKafkaProbe probe = probe()) {
      var start = probe.endOffsets(PaymentCheckoutKafkaProbe.REPLIES);
      sendCapture(probe, saga);
      String eventId = pendingEventId(saga);
      relay.publishPending();
      assertThat(pendingReplies()).isZero();

      jdbc.update(
          "update payments.checkout_reply_outbox set published_at = null where saga_id = ?", saga);
      relay.publishPending();

      var replies = probe.read(PaymentCheckoutKafkaProbe.REPLIES, start, 2);

      assertThat(replies).hasSize(2);
      replies.forEach(
          reply -> {
            assertReply(reply, "PaymentCaptured", saga);
            assertThat(JSON.readTree(reply.value()).path("eventId").asText()).isEqualTo(eventId);
          });
    }
  }

  @Test
  @DisplayName("Publicadores concurrentes respetan el orden de la saga")
  void should_respect_saga_order_when_publishers_run_concurrently() throws Exception {
    UUID saga = UUID.randomUUID();
    UUID captured = UUID.randomUUID();
    UUID refunded = UUID.randomUUID();
    try (PaymentCheckoutKafkaProbe probe = probe()) {
      var start = probe.endOffsets(PaymentCheckoutKafkaProbe.REPLIES);
      insertReply(captured, "PaymentCaptured", saga);
      insertReply(refunded, "PaymentRefunded", saga);

      try (var executor = Executors.newFixedThreadPool(2)) {
        var first = executor.submit(relay::publishPending);
        var second = executor.submit(relay::publishPending);
        first.get(30, TimeUnit.SECONDS);
        second.get(30, TimeUnit.SECONDS);
      }
      publishAllReplies();

      var replies = probe.read(PaymentCheckoutKafkaProbe.REPLIES, start, 2);

      assertReply(replies.get(0), "PaymentCaptured", saga);
      assertReply(replies.get(1), "PaymentRefunded", saga);
      assertThat(replies)
          .allSatisfy(reply -> assertThat(reply.partition()).isEqualTo(replies.get(0).partition()));
    }
  }

  @Test
  @DisplayName("Fallo de persistencia revierte pago y respuesta")
  void should_rollback_capture_result_and_reply_when_outbox_fails() {
    UUID saga = UUID.randomUUID();
    try (PaymentCheckoutKafkaProbe probe = probe()) {
      var dltStart = probe.endOffsets(PaymentCheckoutKafkaProbe.DLT);
      doThrow(new IllegalStateException("outbox down")).when(spiedPaymentEvents).publish(any());
      sendCapture(probe, saga);

      var dlt = probe.read(PaymentCheckoutKafkaProbe.DLT, dltStart, 1);

      assertThat(dlt).hasSize(1);
      assertThat(status(saga)).isEqualTo("CAPTURING");
      assertThat(movements(saga, "CAPTURE"))
          .as("el cargo externo no se revierte con la transacción")
          .isEqualTo(1);
      assertThat(count("select count(*) from payments.checkout_reply_outbox")).isZero();
    } finally {
      reset(spiedPaymentEvents);
    }
  }

  @Test
  @DisplayName("Un fallo de persistencia revierte la anulación")
  void should_rollback_refund_when_outbox_fails() {
    UUID saga = UUID.randomUUID();
    UUID order = UUID.randomUUID();
    try (PaymentCheckoutKafkaProbe probe = probe()) {
      sendCapture(probe, saga, order);
      publishAllReplies();
      var dltStart = probe.endOffsets(PaymentCheckoutKafkaProbe.DLT);
      doThrow(new IllegalStateException("outbox down")).when(spiedPaymentEvents).publish(any());
      probe.sendCommand(saga.toString(), PaymentCheckoutFixtures.refund(saga, order));
      awaitCheckoutCommandsConsumed();

      var dlt = probe.read(PaymentCheckoutKafkaProbe.DLT, dltStart, 1);

      assertThat(dlt).hasSize(1);
      assertThat(status(saga)).isEqualTo("REFUNDING");
      assertThat(movements(saga, "REFUND"))
          .as("la devolución externa no se revierte con la transacción")
          .isEqualTo(1);
      assertThat(
              count(
                  "select count(*) from payments.checkout_reply_outbox where published_at is null"))
          .isZero();
      assertThat(
              count(
                  "select count(*) from payments.checkout_reply_outbox"
                      + " where message->>'type' = 'PaymentRefunded'"))
          .isZero();
    } finally {
      reset(spiedPaymentEvents);
    }
  }

  private void sendCapture(PaymentCheckoutKafkaProbe probe, UUID saga) {
    sendCapture(probe, saga, UUID.randomUUID());
  }

  private void sendCapture(PaymentCheckoutKafkaProbe probe, UUID saga, UUID order) {
    probe.sendCommand(
        saga.toString(), PaymentCheckoutFixtures.capture(saga, order, "10.00", "EUR"));
    awaitCheckoutCommandsConsumed();
  }

  private String pendingEventId(UUID saga) {
    return jdbc.queryForObject(
        """
        select message->>'eventId' from payments.checkout_reply_outbox
        where saga_id = ? and published_at is null
        order by id limit 1
        """,
        String.class,
        saga);
  }

  private void insertReply(UUID eventId, String type, UUID saga) {
    jdbc.update(
        """
        insert into payments.checkout_reply_outbox (event_id, saga_id, occurred_at, message)
        values (?, ?, now(), cast(? as jsonb))
        """,
        eventId,
        saga,
        PaymentCheckoutFixtures.reply(eventId, type, saga));
  }

  private PaymentRepliesKafkaRelay unreachableRelay() {
    Map<String, Object> config = new HashMap<>();
    config.put(ProducerConfig.BOOTSTRAP_SERVERS_CONFIG, "localhost:1");
    config.put(ProducerConfig.DELIVERY_TIMEOUT_MS_CONFIG, 2000);
    config.put(ProducerConfig.REQUEST_TIMEOUT_MS_CONFIG, 1000);
    config.put(ProducerConfig.MAX_BLOCK_MS_CONFIG, 2000);
    config.put(ProducerConfig.KEY_SERIALIZER_CLASS_CONFIG, StringSerializer.class);
    config.put(ProducerConfig.VALUE_SERIALIZER_CLASS_CONFIG, JacksonJsonSerializer.class);
    var factory = new DefaultKafkaProducerFactory<Object, Object>(config);
    return new PaymentRepliesKafkaRelay(
        jdbc, new TransactionTemplate(manager), factory, TraceContext.noop());
  }
}
