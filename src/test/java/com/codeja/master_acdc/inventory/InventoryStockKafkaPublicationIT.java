package com.codeja.master_acdc.inventory;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.codeja.master_acdc.IntegrationTest;
import com.codeja.master_acdc.inventory.api.StockProjection;
import com.codeja.master_acdc.inventory.infrastructure.adapters.out.messaging.InventoryStockKafkaRelay;
import com.codeja.master_acdc.inventory.infrastructure.tracing.TraceContext;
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
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.kafka.core.DefaultKafkaProducerFactory;
import org.springframework.kafka.core.ProducerFactory;
import org.springframework.kafka.support.serializer.JacksonJsonSerializer;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import org.testcontainers.kafka.KafkaContainer;
import tools.jackson.databind.json.JsonMapper;

class InventoryStockKafkaPublicationIT extends IntegrationTest {
  private static final String TOPIC = "inventory.stock-levels";
  private static final Duration TIMEOUT = Duration.ofSeconds(30);
  private static final JsonMapper JSON = JsonMapper.builder().build();
  private static final SchemaRegistry SCHEMAS =
      SchemaRegistry.withDefaultDialect(
          SpecificationVersion.DRAFT_2020_12,
          builder -> builder.nodeReader(reader -> reader.jsonMapper(JSON)));

  @Autowired private InventoryStockKafkaRelay relay;
  @Autowired private StockProjection projection;
  @Autowired private KafkaContainer kafka;
  @Autowired private PlatformTransactionManager transactions;
  @Autowired private DataSource dataSource;
  @Autowired private JdbcTemplate jdbc;

  @Test
  @DisplayName("Publicadores concurrentes conservan el orden por producto")
  void should_not_advance_later_version_when_earlier_is_locked() throws Exception {
    UUID productId = UUID.randomUUID();
    insertStock(productId, 10, 3);
    insertPending(productId, 2, 10);
    insertPending(productId, 3, 10);

    try (Connection blocker = dataSource.getConnection()) {
      blocker.setAutoCommit(false);
      lockRow(blocker, productId, 2);

      relay.publishPending();

      assertThat(isPublished(productId, 2)).isFalse();
      assertThat(isPublished(productId, 3)).isFalse();
      assertThat(recordsFor(productId, 0, Duration.ofSeconds(2))).isEmpty();
      blocker.rollback();
    }

    relay.publishPending();
    relay.publishPending();

    var records = recordsFor(productId, 2, TIMEOUT);
    assertThat(records)
        .extracting(record -> JSON.readTree(record.value()).path("stockVersion").asLong())
        .containsExactly(2L, 3L);
    assertThat(records)
        .extracting(ConsumerRecord::partition)
        .containsOnly(records.getFirst().partition());
  }

  @Test
  @DisplayName("Broker caído conserva publicaciones pendientes")
  void should_keep_event_pending_when_broker_is_unavailable() {
    UUID productId = UUID.randomUUID();
    insertStock(productId, 4, 1);
    projection.publish(List.of(productId));
    UUID eventId = eventId(productId);

    var unreachable =
        new InventoryStockKafkaRelay(
            jdbc,
            new TransactionTemplate(transactions),
            producerFactory("localhost:1"),
            TOPIC,
            TraceContext.noop());
    assertThatThrownBy(unreachable::publishPending).isInstanceOf(RuntimeException.class);
    assertThat(isPublished(productId, 1)).isFalse();

    relay.publishPending();

    var record = recordsFor(productId, 1, TIMEOUT).getFirst();
    assertThat(JSON.readTree(record.value()).path("eventId").asText())
        .isEqualTo(eventId.toString());
    assertThat(isPublished(productId, 1)).isTrue();
  }

  @Test
  @DisplayName("Reintento de disponibilidad")
  void should_republish_same_event_when_relay_recovers() {
    UUID productId = UUID.randomUUID();
    insertStock(productId, 6, 2);
    projection.publish(List.of(productId));
    UUID eventId = eventId(productId);

    var unreachable =
        new InventoryStockKafkaRelay(
            jdbc,
            new TransactionTemplate(transactions),
            producerFactory("localhost:1"),
            TOPIC,
            TraceContext.noop());
    assertThatThrownBy(unreachable::publishPending).isInstanceOf(RuntimeException.class);
    assertThat(isPublished(productId, 2)).isFalse();
    assertThat(available(productId)).isEqualTo(6);

    relay.publishPending();

    var record = recordsFor(productId, 1, TIMEOUT).getFirst();
    assertThat(JSON.readTree(record.value()).path("eventId").asText())
        .isEqualTo(eventId.toString());
    assertThat(JSON.readTree(record.value()).path("payload").path("available").asInt())
        .isEqualTo(6);
    assertThat(isPublished(productId, 2)).isTrue();
    assertThat(available(productId)).isEqualTo(6);
  }

  @Test
  void should_publish_valid_message_when_pending_stock_is_claimed() throws Exception {
    UUID productId = UUID.randomUUID();
    insertStock(productId, 0, 1);
    projection.publish(List.of(productId));

    relay.publishPending();

    var record = recordsFor(productId, 1, TIMEOUT).getFirst();
    assertThat(record.key()).isEqualTo(productId.toString());
    assertThat(schemaErrors(record.value())).isEmpty();
    assertThat(JSON.readTree(record.value()).path("payload").path("available").asInt()).isZero();
  }

  private void insertStock(UUID productId, int available, long version) {
    jdbc.update(
        "insert into stock (product_id, available, stock_version) values (?, ?, ?)",
        productId,
        available,
        version);
  }

  private void insertPending(UUID productId, long version, int available) {
    UUID eventId = UUID.randomUUID();
    String message =
        """
        {"eventId":"%s","type":"StockLevelChanged","version":1,
         "occurredAt":"2026-12-03T10:15:30Z","productId":"%s","stockVersion":%d,
         "payload":{"available":%d}}
        """
            .formatted(eventId, productId, version, available);
    jdbc.update(
        """
        insert into inventory_stock_outbox
        (product_id, stock_version, event_id, occurred_at, message)
        values (?, ?, ?, now(), cast(? as jsonb))
        """,
        productId,
        version,
        eventId,
        message);
  }

  private UUID eventId(UUID productId) {
    return jdbc.queryForObject(
        "select event_id from inventory_stock_outbox where product_id = ?", UUID.class, productId);
  }

  private int available(UUID productId) {
    return jdbc.queryForObject(
        "select available from stock where product_id = ?", Integer.class, productId);
  }

  private boolean isPublished(UUID productId, long version) {
    return Boolean.TRUE.equals(
        jdbc.queryForObject(
            """
            select published_at is not null from inventory_stock_outbox
            where product_id = ? and stock_version = ?
            """,
            Boolean.class,
            productId,
            version));
  }

  private void lockRow(Connection connection, UUID productId, long version) throws SQLException {
    try (PreparedStatement statement =
        connection.prepareStatement(
            """
            select product_id from inventory_stock_outbox
            where product_id = ? and stock_version = ? for update
            """)) {
      statement.setObject(1, productId);
      statement.setLong(2, version);
      try (ResultSet rows = statement.executeQuery()) {
        boolean found = rows.next();
        assertThat(found).isTrue();
      }
    }
  }

  private List<ConsumerRecord<String, String>> recordsFor(
      UUID productId, int expected, Duration timeout) {
    List<ConsumerRecord<String, String>> found = new ArrayList<>();
    try (KafkaConsumer<String, String> consumer = new KafkaConsumer<>(consumerProperties())) {
      consumer.subscribe(List.of(TOPIC));
      Awaitility.await()
          .atMost(timeout)
          .untilAsserted(
              () -> {
                consumer
                    .poll(Duration.ofMillis(500))
                    .forEach(
                        record -> {
                          if (productId.toString().equals(record.key())) {
                            found.add(record);
                          }
                        });
                assertThat(found).hasSize(expected);
              });
    }
    return found;
  }

  private Properties consumerProperties() {
    Properties properties = new Properties();
    properties.put(ConsumerConfig.BOOTSTRAP_SERVERS_CONFIG, kafka.getBootstrapServers());
    properties.put(ConsumerConfig.GROUP_ID_CONFIG, "stock-levels-" + UUID.randomUUID());
    properties.put(ConsumerConfig.KEY_DESERIALIZER_CLASS_CONFIG, StringDeserializer.class);
    properties.put(ConsumerConfig.VALUE_DESERIALIZER_CLASS_CONFIG, StringDeserializer.class);
    properties.put(ConsumerConfig.AUTO_OFFSET_RESET_CONFIG, "earliest");
    properties.put(ConsumerConfig.ENABLE_AUTO_COMMIT_CONFIG, "false");
    return properties;
  }

  private List<String> schemaErrors(String json) {
    return SCHEMAS
        .getSchema(
            JSON.readTree(Path.of("api", "events", "stock-level-changed.v1.schema.json").toFile()))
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
