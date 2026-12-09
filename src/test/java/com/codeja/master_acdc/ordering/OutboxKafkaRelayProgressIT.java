package com.codeja.master_acdc.ordering;

import static org.assertj.core.api.Assertions.assertThat;

import java.sql.Connection;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Properties;
import java.util.UUID;
import org.apache.kafka.clients.consumer.ConsumerConfig;
import org.apache.kafka.clients.consumer.ConsumerRecord;
import org.apache.kafka.clients.consumer.KafkaConsumer;
import org.apache.kafka.common.serialization.StringDeserializer;
import org.awaitility.Awaitility;
import org.bson.Document;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.data.mongodb.core.MongoTemplate;
import org.springframework.transaction.PlatformTransactionManager;
import org.testcontainers.kafka.KafkaContainer;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

class OutboxKafkaRelayProgressIT extends CheckoutHttpSupport {
  private static final String TOPIC = "ordering.order-events";
  private static final Duration TIMEOUT = Duration.ofSeconds(30);
  private static final JsonMapper JSON = JsonMapper.builder().build();

  @Autowired KafkaContainer kafka;

  @Autowired
  com.codeja.master_acdc.ordering.infrastructure.adapters.out.messaging.OutboxKafkaRelay
      orderEventsRelay;

  @Autowired MongoTemplate mongo;
  @Autowired PlatformTransactionManager transactions;
  @Autowired javax.sql.DataSource dataSource;

  @Test
  @DisplayName("Pasos con igual versión no se adelantan entre publicadores")
  void should_not_publish_later_steps_when_earlier_step_is_locked() throws Exception {
    UUID blocked = completed(2);
    jdbc.update("update stock set available = 10 where product_id = ?", product);
    UUID other = completed(2);

    try (Connection blocker = dataSource.getConnection()) {
      blocker.setAutoCommit(false);
      lockFirstPending(blocker, blocked);
      orderEventsRelay.publishPending();
      assertThat(recordsFor(blocked, 0)).isEmpty();
      publishAll();
      assertThat(recordsFor(other, 7)).hasSize(7);
      blocker.rollback();
    }

    publishAll();
    var records = recordsFor(blocked, 7);
    assertThat(records)
        .extracting(record -> JSON.readTree(record.value()).path("type").asText())
        .containsExactly(
            "OrderPlaced",
            "OrderCheckoutProgressed",
            "OrderCheckoutProgressed",
            "OrderCheckoutProgressed",
            "OrderCheckoutProgressed",
            "OrderConfirmed",
            "OrderCheckoutProgressed");
    assertThat(records)
        .extracting(ConsumerRecord::partition)
        .containsOnly(records.getFirst().partition());
  }

  @Test
  @DisplayName("Paso confirmado se publica con identidad estable")
  void should_resend_same_progress_identity_when_marking_fails() throws Exception {
    UUID orderId = completed(2);
    publishAll();
    awaitOrderProjections();
    var first = progressRecords(orderId, "PAYMENT_CAPTURED", 7);
    assertThat(first).hasSize(1);
    String eventId = JSON.readTree(first.getFirst().value()).path("eventId").asText();
    String occurredAt = JSON.readTree(first.getFirst().value()).path("occurredAt").asText();

    jdbc.update("update outbox_event set published_at = null where event_id = ?::uuid", eventId);
    publishAll();

    var resent = progressRecords(orderId, "PAYMENT_CAPTURED", 8);
    assertThat(resent).hasSize(2);
    assertThat(resent)
        .allSatisfy(
            record -> {
              JsonNode message = JSON.readTree(record.value());
              assertThat(message.path("eventId").asText()).isEqualTo(eventId);
              assertThat(message.path("occurredAt").asText()).isEqualTo(occurredAt);
              assertThat(message.path("payload").path("sagaVersion").asInt()).isEqualTo(3);
            });
    assertThat(detail(orderId).getList("eventHistory", Document.class))
        .filteredOn(entry -> eventId.equals(String.valueOf(entry.get("eventId"))))
        .hasSize(1);
  }

  private UUID completed(int quantity) throws Exception {
    UUID orderId = accepted(quantity);
    settleCheckout();
    sendReply(CheckoutKafka.paymentCaptured(orderId), orderId);
    settleCheckout();
    return orderId;
  }

  private void lockFirstPending(Connection blocker, UUID orderId) throws Exception {
    try (var statement =
        blocker.prepareStatement(
            """
            select id from outbox_event
            where aggregate_id = ? and message is not null and published_at is null
            order by aggregate_version, id limit 1 for update
            """)) {
      statement.setObject(1, orderId);
      try (var rows = statement.executeQuery()) {
        boolean locked = rows.next();
        assertThat(locked).isTrue();
      }
    }
  }

  private List<ConsumerRecord<String, String>> progressRecords(
      UUID orderId, String step, int expected) {
    return recordsFor(orderId, expected).stream()
        .filter(record -> "OrderCheckoutProgressed".equals(type(record)))
        .filter(
            record ->
                step.equals(JSON.readTree(record.value()).path("payload").path("step").asText()))
        .toList();
  }

  private void publishAll() {
    int previous = -1;
    while (true) {
      orderEventsRelay.publishPending();
      int pending =
          jdbc.queryForObject(
              """
              select count(*) from outbox_event
              where message is not null and published_at is null
              """,
              Integer.class);
      if (pending == 0 || pending == previous) {
        return;
      }
      previous = pending;
    }
  }

  private List<ConsumerRecord<String, String>> recordsFor(UUID orderId, int expected) {
    Properties properties = new Properties();
    properties.put(ConsumerConfig.BOOTSTRAP_SERVERS_CONFIG, kafka.getBootstrapServers());
    properties.put(ConsumerConfig.GROUP_ID_CONFIG, "progress-relay-" + UUID.randomUUID());
    properties.put(ConsumerConfig.KEY_DESERIALIZER_CLASS_CONFIG, StringDeserializer.class);
    properties.put(ConsumerConfig.VALUE_DESERIALIZER_CLASS_CONFIG, StringDeserializer.class);
    properties.put(ConsumerConfig.AUTO_OFFSET_RESET_CONFIG, "earliest");
    properties.put(ConsumerConfig.ENABLE_AUTO_COMMIT_CONFIG, "false");
    List<ConsumerRecord<String, String>> found = new ArrayList<>();
    java.util.Set<String> positions = new java.util.HashSet<>();
    try (KafkaConsumer<String, String> consumer = new KafkaConsumer<>(properties)) {
      consumer.subscribe(List.of(TOPIC));
      Awaitility.await()
          .atMost(TIMEOUT)
          .untilAsserted(
              () -> {
                consumer
                    .poll(Duration.ofMillis(500))
                    .forEach(
                        record -> {
                          if (orderId.toString().equals(record.key())
                              && positions.add(record.partition() + ":" + record.offset())) {
                            found.add(record);
                          }
                        });
                assertThat(found).hasSize(expected);
              });
    }
    return List.copyOf(found);
  }

  private String type(ConsumerRecord<String, String> record) {
    return JSON.readTree(record.value()).path("type").asText();
  }

  private Document detail(UUID orderId) {
    var document = mongo.findById(orderId, Document.class, "order_details");
    assertThat(document).isNotNull();
    return document;
  }
}
