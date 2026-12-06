package com.codeja.master_acdc.ordering;

import static org.assertj.core.api.Assertions.assertThat;

import com.codeja.master_acdc.ordering.domain.model.Order;
import com.codeja.master_acdc.ordering.domain.model.OrderLine;
import com.codeja.master_acdc.ordering.infrastructure.adapters.in.messaging.KafkaConsumerFailureHandling;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.OptionalLong;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicInteger;
import org.apache.kafka.clients.admin.Admin;
import org.apache.kafka.clients.admin.NewTopic;
import org.apache.kafka.clients.consumer.OffsetAndMetadata;
import org.apache.kafka.clients.producer.RecordMetadata;
import org.apache.kafka.common.TopicPartition;
import org.awaitility.Awaitility;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.dao.DataAccessResourceFailureException;
import org.springframework.kafka.core.KafkaAdmin;

class CheckoutRepliesDeadLetterIT extends CheckoutSupport {
  private static final UUID PRODUCT = UUID.fromString("11111111-1111-1111-1111-111111111111");
  private static final String GROUP = "checkout-orchestrator";

  @Autowired private KafkaConsumerFailureHandling checkoutFailures;
  @Autowired private KafkaAdmin kafkaAdmin;

  @Test
  @DisplayName("Canal de respuestas y grupo quedan declarados")
  void should_declare_replies_and_group_when_consuming() throws Exception {
    try (Admin admin = Admin.create(kafkaAdmin.getConfigurationProperties())) {
      var replies = admin.describeTopics(List.of(CheckoutKafka.REPLIES)).allTopicNames().get();
      var dlt = admin.describeTopics(List.of(CheckoutKafka.REPLIES_DLT)).allTopicNames().get();
      assertThat(replies.get(CheckoutKafka.REPLIES).partitions()).hasSize(6);
      assertThat(dlt.get(CheckoutKafka.REPLIES_DLT).partitions()).hasSize(6);
    }
    UUID saga = reserving();
    sendReply(CheckoutKafka.stockReserved(saga), saga);
    settleCheckout();
    assertThat(sagaState(saga)).isEqualTo("CAPTURING_PAYMENT");
  }

  @Test
  @DisplayName("Respuesta sin SAGA se conserva como anomalía")
  void should_send_reply_to_dlt_when_saga_is_missing() {
    UUID saga = UUID.randomUUID();

    sendReply(CheckoutKafka.stockReserved(saga), saga);

    assertThat(kafkaClient().deadLetters(saga, 1)).hasSize(1);
    assertThat(sagaState(saga)).isNull();
    assertThat(
            jdbc.queryForObject(
                "select count(*) from checkout_saga where id = ?", Integer.class, saga))
        .isZero();
  }

  @Test
  @DisplayName("Fallo transitorio conserva pendiente la respuesta")
  void should_retry_without_dlt_when_storage_fails_transiently() {
    UUID saga = reserving();
    AtomicInteger attempts = new AtomicInteger();
    org.mockito.Mockito.doAnswer(
            invocation -> {
              if (attempts.incrementAndGet() <= 5) {
                throw new DataAccessResourceFailureException("down");
              }
              return invocation.callRealMethod();
            })
        .when(spiedCheckoutSagas)
        .load(saga);

    sendReply(CheckoutKafka.stockReserved(saga), saga);

    Awaitility.await()
        .atMost(Duration.ofSeconds(30))
        .untilAsserted(() -> assertThat(sagaState(saga)).isEqualTo("CAPTURING_PAYMENT"));
    assertThat(
            kafkaClient()
                .noRecords(CheckoutKafka.REPLIES_DLT, saga.toString(), Duration.ofSeconds(2)))
        .isTrue();
    assertThat(attempts.get()).isGreaterThanOrEqualTo(6);
  }

  @Test
  @DisplayName("Inesperadas agotan presupuesto sin reiniciarlo")
  void should_recover_to_dlt_when_unexpected_failures_exhaust_budget() {
    UUID saga = reserving();
    org.mockito.Mockito.doThrow(new IllegalStateException("unexpected"))
        .when(spiedCheckoutSagas)
        .load(saga);

    sendReply(CheckoutKafka.stockReserved(saga), saga);

    assertThat(kafkaClient().deadLetters(saga, 1)).hasSize(1);
    assertThat(sagaState(saga)).isEqualTo("RESERVING_STOCK");
    assertThat(commands(CheckoutKafka.PAYMENTS_COMMANDS, saga)).isZero();
  }

  @Test
  @DisplayName("Destino de rechazos caído impide avanzar el offset")
  void should_not_advance_offset_when_dlt_does_not_confirm() throws Exception {
    UUID saga = reserving();
    deleteDlt();
    try {
      RecordMetadata poison = kafkaClient().sendReply("{veneno", saga.toString());
      kafkaClient().sendReply(CheckoutKafka.stockReserved(saga), saga.toString());

      Awaitility.await()
          .atMost(Duration.ofSeconds(30))
          .untilAsserted(
              () ->
                  assertThat(
                          checkoutFailures.recoveryFailures(
                              GROUP, CheckoutKafka.REPLIES, poison.partition(), poison.offset()))
                      .isGreaterThanOrEqualTo(2));
      assertThat(committedOffset(poison.partition()).orElse(-1L)).isIn(-1L, poison.offset());
    } finally {
      createDlt();
    }

    assertThat(kafkaClient().deadLetters(saga, 1)).hasSize(1);
    Awaitility.await()
        .atMost(Duration.ofSeconds(30))
        .untilAsserted(() -> assertThat(sagaState(saga)).isEqualTo("CAPTURING_PAYMENT"));
  }

  private UUID reserving() {
    Order order = pendingOrder(List.of(new OrderLine(PRODUCT, 2)));
    UUID saga = UUID.randomUUID();
    start(saga, order, "25.30");
    jdbc.update("delete from checkout_command_outbox where saga_id = ?", saga);
    return saga;
  }

  private OptionalLong committedOffset(int partition) throws Exception {
    try (Admin admin = Admin.create(kafkaAdmin.getConfigurationProperties())) {
      Map<TopicPartition, OffsetAndMetadata> offsets =
          admin.listConsumerGroupOffsets(GROUP).partitionsToOffsetAndMetadata().get();
      OffsetAndMetadata metadata =
          offsets.get(new TopicPartition(CheckoutKafka.REPLIES, partition));
      return metadata == null ? OptionalLong.empty() : OptionalLong.of(metadata.offset());
    }
  }

  private void deleteDlt() throws Exception {
    try (Admin admin = Admin.create(kafkaAdmin.getConfigurationProperties())) {
      admin.deleteTopics(List.of(CheckoutKafka.REPLIES_DLT)).all().get();
    }
  }

  private void createDlt() throws Exception {
    try (Admin admin = Admin.create(kafkaAdmin.getConfigurationProperties())) {
      admin
          .createTopics(List.of(new NewTopic(CheckoutKafka.REPLIES_DLT, 6, (short) 1)))
          .all()
          .get();
    }
  }
}
