package com.codeja.master_acdc.ordering;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.argThat;
import static org.mockito.Mockito.doAnswer;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.codeja.master_acdc.ordering.domain.event.OrderConfirmed;
import com.codeja.master_acdc.ordering.infrastructure.adapters.out.messaging.OutboxKafkaRelay;
import com.networknt.schema.SchemaRegistry;
import com.networknt.schema.SpecificationVersion;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Duration;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Properties;
import java.util.UUID;
import javax.sql.DataSource;
import org.apache.kafka.clients.consumer.ConsumerConfig;
import org.apache.kafka.clients.consumer.ConsumerRecord;
import org.apache.kafka.clients.consumer.KafkaConsumer;
import org.apache.kafka.clients.producer.ProducerConfig;
import org.apache.kafka.common.serialization.StringDeserializer;
import org.apache.kafka.common.serialization.StringSerializer;
import org.awaitility.Awaitility;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.kafka.core.DefaultKafkaProducerFactory;
import org.springframework.kafka.core.ProducerFactory;
import org.springframework.kafka.support.serializer.JacksonJsonSerializer;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import org.testcontainers.kafka.KafkaContainer;

class OrderEventsKafkaPublicationIT extends OrderEventSupport {
  private static final String TOPIC = "ordering.order-events";
  private static final Duration TIMEOUT = Duration.ofSeconds(30);
  private static final SchemaRegistry SCHEMAS =
      SchemaRegistry.withDefaultDialect(
          SpecificationVersion.DRAFT_2020_12,
          builder -> builder.nodeReader(reader -> reader.jsonMapper(JSON)));

  @Autowired private OutboxKafkaRelay relay;
  @Autowired private KafkaContainer kafka;
  @Autowired private PlatformTransactionManager transactions;
  @Autowired private DataSource dataSource;

  @Test
  @DisplayName("Confirmación publica un registro válido contra el esquema")
  void should_publish_valid_record_when_order_is_confirmed() throws Exception {
    UUID id = create();
    command(id, "confirmation").andExpect(status().isOk());

    publishAll();

    var records = recordsFor(id, 3);
    var confirmation = only(records, "OrderConfirmed");
    assertThat(confirmation.key()).isEqualTo(id.toString());
    assertThat(schemaErrors("order-confirmed", confirmation.value())).isEmpty();
    assertThat(stock()).isEqualTo(8);
  }

  @Test
  @DisplayName("Fallo al registrar el evento revierte el pedido")
  void should_not_publish_confirmation_when_event_write_fails() throws Exception {
    UUID id = create();
    doAnswer(
            call -> {
              call.callRealMethod();
              throw new DataIntegrityViolationException("failure after durable append");
            })
        .when(spiedOrderEvents)
        .publish(argThat(events -> events.stream().anyMatch(OrderConfirmed.class::isInstance)));

    assertThatThrownBy(() -> command(id, "confirmation"))
        .hasRootCauseInstanceOf(DataIntegrityViolationException.class);

    publishAll();
    var records = recordsFor(id, 2);
    assertThat(records).noneMatch(record -> "OrderConfirmed".equals(type(record)));
  }

  @Test
  @DisplayName("Eventos del mismo pedido en la misma partición y en orden")
  void should_publish_in_one_partition_and_version_order_when_events_share_order()
      throws Exception {
    UUID id = create();
    command(id, "confirmation").andExpect(status().isOk());

    publishAll();

    var records = recordsFor(id, 3);
    assertThat(records)
        .extracting(record -> JSON.readTree(record.value()).path("aggregateVersion").asInt())
        .containsExactly(1, 2, 3);
    assertThat(records)
        .extracting(ConsumerRecord::partition)
        .containsOnly(records.getFirst().partition());
  }

  @Test
  @DisplayName("Una versión posterior no adelanta a una anterior pendiente")
  void should_not_advance_later_version_when_earlier_is_locked() throws Exception {
    UUID id = UUID.randomUUID();
    insertPending(id, 2);
    insertPending(id, 3);

    try (Connection blocker = dataSource.getConnection()) {
      blocker.setAutoCommit(false);
      lockRow(blocker, id, 2);

      relay.publishPending();

      assertThat(isPublished(id, 2)).isFalse();
      assertThat(isPublished(id, 3)).isFalse();
      assertNoRecordsFor(id);
      blocker.rollback();
    }

    publishAll();

    var records = recordsFor(id, 2);
    assertThat(records)
        .extracting(record -> JSON.readTree(record.value()).path("aggregateVersion").asInt())
        .containsExactly(2, 3);
    assertThat(records)
        .extracting(ConsumerRecord::partition)
        .containsOnly(records.getFirst().partition());
  }

  @Test
  @DisplayName("Broker no disponible deja el evento pendiente")
  void should_keep_event_pending_when_broker_is_unavailable() throws Exception {
    UUID id = create();
    command(id, "confirmation").andExpect(status().isOk());
    String eventId = confirmationEventId(id);
    var unreachable =
        new OutboxKafkaRelay(
            jdbc, new TransactionTemplate(transactions), producerFactory("localhost:1"), TOPIC);

    assertThatThrownBy(unreachable::publishPending).isInstanceOf(RuntimeException.class);
    assertThat(pendingCount(id)).isEqualTo(3);

    publishAll();

    var confirmation = only(recordsFor(id, 3), "OrderConfirmed");
    assertThat(JSON.readTree(confirmation.value()).path("eventId").asText()).isEqualTo(eventId);
  }

  @Test
  @DisplayName("Fallo al marcar publicado permite reenviar")
  void should_resend_with_same_identity_when_marking_published_fails() throws Exception {
    UUID id = create();
    command(id, "confirmation").andExpect(status().isOk());
    publishAll();
    recordsFor(id, 3);
    String eventId = confirmationEventId(id);
    jdbc.update(
        """
        update outbox_event set published_at = null
        where aggregate_id = ? and event_type = 'order.confirmed.v1'
        """,
        id);

    publishAll();

    var confirmations =
        recordsFor(id, 4).stream().filter(record -> "OrderConfirmed".equals(type(record))).toList();
    assertThat(confirmations).hasSize(2);
    assertThat(confirmations)
        .allSatisfy(
            record ->
                assertThat(JSON.readTree(record.value()).path("eventId").asText())
                    .isEqualTo(eventId));
  }

  @Test
  @DisplayName("Reembolso publica un registro válido contra el esquema")
  void should_publish_refund_record_when_order_is_refunded() throws Exception {
    UUID id = create();
    command(id, "confirmation").andExpect(status().isOk());
    command(id, "refund").andExpect(status().isOk());
    assertThat(
            jdbc.queryForObject(
                """
                select count(*) from outbox_event
                where aggregate_id = ? and event_type = 'order.refunded.v1' and message is not null
                """,
                Integer.class,
                id))
        .isEqualTo(1);

    publishAll();

    var records = recordsFor(id, 4);
    var refunded = only(records, "OrderRefunded");
    assertThat(refunded.key()).isEqualTo(id.toString());
    assertThat(JSON.readTree(refunded.value()).path("aggregateVersion").asInt()).isEqualTo(4);
    assertThat(schemaErrors("order-refunded", refunded.value())).isEmpty();
    assertThat(records)
        .extracting(record -> JSON.readTree(record.value()).path("aggregateVersion").asInt())
        .containsExactly(1, 2, 3, 4);
  }

  private void publishAll() {
    int previous = -1;
    while (true) {
      relay.publishPending();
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

  private void insertPending(UUID orderId, int version) {
    String eventId = UUID.randomUUID().toString();
    String message =
        """
        {"eventId":"%s","type":"OrderConfirmed","version":1,
        "occurredAt":"2026-12-03T10:00:00Z","orderId":"%s",
        "aggregateVersion":%d,"payload":{}}
        """
            .formatted(eventId, orderId, version);
    jdbc.update(
        """
        insert into outbox_event
        (aggregate_id, aggregate_version, event_type, payload, occurred_at, message)
        values (?, ?, 'order.confirmed.v1', '{}'::jsonb, now(), cast(? as jsonb))
        """,
        orderId,
        version,
        message);
  }

  private void lockRow(Connection connection, UUID orderId, int version) throws SQLException {
    try (PreparedStatement statement =
        connection.prepareStatement(
            """
            select id from outbox_event where aggregate_id = ? and aggregate_version = ? for update
            """)) {
      statement.setObject(1, orderId);
      statement.setInt(2, version);
      try (ResultSet rows = statement.executeQuery()) {
        boolean found = rows.next();
        assertThat(found).isTrue();
      }
    }
  }

  private boolean isPublished(UUID orderId, int version) {
    return Boolean.TRUE.equals(
        jdbc.queryForObject(
            """
            select published_at is not null from outbox_event
            where aggregate_id = ? and aggregate_version = ?
            """,
            Boolean.class,
            orderId,
            version));
  }

  private void assertNoRecordsFor(UUID id) {
    try (KafkaConsumer<String, String> consumer = new KafkaConsumer<>(consumerProperties())) {
      consumer.subscribe(List.of(TOPIC));
      long deadline = System.nanoTime() + Duration.ofSeconds(2).toNanos();
      while (System.nanoTime() < deadline) {
        consumer
            .poll(Duration.ofMillis(200))
            .forEach(record -> assertThat(record.key()).isNotEqualTo(id.toString()));
      }
    }
  }

  private Properties consumerProperties() {
    Properties properties = new Properties();
    properties.put(ConsumerConfig.BOOTSTRAP_SERVERS_CONFIG, kafka.getBootstrapServers());
    properties.put(ConsumerConfig.GROUP_ID_CONFIG, "order-events-" + UUID.randomUUID());
    properties.put(ConsumerConfig.KEY_DESERIALIZER_CLASS_CONFIG, StringDeserializer.class);
    properties.put(ConsumerConfig.VALUE_DESERIALIZER_CLASS_CONFIG, StringDeserializer.class);
    properties.put(ConsumerConfig.AUTO_OFFSET_RESET_CONFIG, "earliest");
    properties.put(ConsumerConfig.ENABLE_AUTO_COMMIT_CONFIG, "false");
    return properties;
  }

  private List<ConsumerRecord<String, String>> recordsFor(UUID id, int expected) {
    Properties properties = consumerProperties();
    List<ConsumerRecord<String, String>> found = new ArrayList<>();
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
                          if (id.toString().equals(record.key())) {
                            found.add(record);
                          }
                        });
                assertThat(found).hasSize(expected);
              });
    }
    return found;
  }

  private ConsumerRecord<String, String> only(
      List<ConsumerRecord<String, String>> records, String type) {
    return records.stream().filter(record -> type.equals(type(record))).findFirst().orElseThrow();
  }

  private String type(ConsumerRecord<String, String> record) {
    return JSON.readTree(record.value()).path("type").asText();
  }

  private String confirmationEventId(UUID id) {
    return jdbc.queryForObject(
        """
        select message->>'eventId' from outbox_event
        where aggregate_id = ? and event_type = 'order.confirmed.v1'
        """,
        String.class,
        id);
  }

  private int pendingCount(UUID id) {
    return jdbc.queryForObject(
        """
        select count(*) from outbox_event
        where aggregate_id = ? and message is not null and published_at is null
        """,
        Integer.class,
        id);
  }

  private List<String> schemaErrors(String file, String json) {
    return SCHEMAS
        .getSchema(JSON.readTree(Path.of("api", "events", file + ".v1.schema.json").toFile()))
        .validate(JSON.readTree(json))
        .stream()
        .map(error -> error.getInstanceLocation() + " " + error.getMessage())
        .toList();
  }

  private static ProducerFactory<Object, Object> producerFactory(String bootstrap) {
    Map<String, Object> properties = new HashMap<>();
    properties.put(ProducerConfig.BOOTSTRAP_SERVERS_CONFIG, bootstrap);
    properties.put(ProducerConfig.KEY_SERIALIZER_CLASS_CONFIG, StringSerializer.class);
    properties.put(ProducerConfig.VALUE_SERIALIZER_CLASS_CONFIG, JacksonJsonSerializer.class);
    properties.put(ProducerConfig.MAX_BLOCK_MS_CONFIG, 500);
    properties.put(ProducerConfig.REQUEST_TIMEOUT_MS_CONFIG, 500);
    properties.put(ProducerConfig.DELIVERY_TIMEOUT_MS_CONFIG, 1000);
    return new DefaultKafkaProducerFactory<>(properties);
  }
}
