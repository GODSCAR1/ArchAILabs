package com.codeja.master_acdc.ordering;

import com.codeja.master_acdc.IntegrationTest;
import com.codeja.master_acdc.ordering.application.port.OrderProjectionEvent;
import com.codeja.master_acdc.ordering.application.port.ProjectOrderDetail;
import com.codeja.master_acdc.ordering.application.port.ProjectOrderSummary;
import com.codeja.master_acdc.ordering.domain.model.OrderStatus;
import com.codeja.master_acdc.ordering.infrastructure.adapters.in.projection.LegacyOrderProjectionPass;
import com.codeja.master_acdc.ordering.infrastructure.adapters.out.messaging.OutboxKafkaRelay;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Properties;
import java.util.UUID;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import org.apache.kafka.clients.admin.Admin;
import org.apache.kafka.clients.admin.AlterConfigOp;
import org.apache.kafka.clients.admin.ConfigEntry;
import org.apache.kafka.clients.consumer.ConsumerConfig;
import org.apache.kafka.clients.consumer.ConsumerRecord;
import org.apache.kafka.clients.consumer.KafkaConsumer;
import org.apache.kafka.clients.consumer.OffsetAndMetadata;
import org.apache.kafka.clients.producer.KafkaProducer;
import org.apache.kafka.clients.producer.ProducerConfig;
import org.apache.kafka.clients.producer.ProducerRecord;
import org.apache.kafka.common.TopicPartition;
import org.apache.kafka.common.config.ConfigResource;
import org.apache.kafka.common.serialization.ByteArrayDeserializer;
import org.apache.kafka.common.serialization.ByteArraySerializer;
import org.apache.kafka.common.serialization.StringDeserializer;
import org.apache.kafka.common.serialization.StringSerializer;
import org.awaitility.Awaitility;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.kafka.autoconfigure.KafkaConnectionDetails;
import org.springframework.data.mongodb.core.MongoTemplate;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.kafka.config.KafkaListenerEndpointRegistry;
import org.springframework.kafka.core.KafkaAdmin;
import org.springframework.kafka.listener.MessageListenerContainer;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ObjectNode;

public abstract class OrderProjectionTestSupport extends IntegrationTest {
  protected static final Instant AT = Instant.parse("2026-12-01T10:00:00Z");
  protected static final JsonMapper JSON = JsonMapper.builder().build();
  protected static final String ORDER_EVENTS_TOPIC = "ordering.order-events";
  protected static final String ORDER_EVENTS_DLT = "ordering.order-events-dlt";
  protected final UUID id = UUID.randomUUID();
  protected final UUID customer = UUID.randomUUID();
  protected final UUID product = UUID.randomUUID();
  @Autowired protected JdbcTemplate jdbc;
  @Autowired protected MongoTemplate mongo;
  @Autowired protected ProjectOrderSummary summaries;
  @Autowired protected ProjectOrderDetail details;
  @Autowired protected OutboxKafkaRelay relay;
  @Autowired protected LegacyOrderProjectionPass legacyPass;
  @Autowired protected KafkaListenerEndpointRegistry listeners;
  @Autowired protected KafkaConnectionDetails kafkaConnectionDetails;
  @Autowired protected KafkaAdmin kafkaAdmin;

  protected void seedOrderRows() {
    jdbc.update("insert into customers(id,name) values (?, 'Ana')", customer);
    jdbc.update("insert into orders(id,customer_id,status) values (?, ?, 'PENDING')", id, customer);
    jdbc.update(
        "insert into order_lines(order_id,product_id,quantity) values (?, ?, 3)", id, product);
    jdbc.update("insert into stock(product_id,available) values (?, 7)", product);
  }

  protected void seedPlaced() {
    seedOrderRows();
    OrderReadModelFixtures.capture(jdbc, Map.of(product, "Producto"));
  }

  /** Fila legada de transición: {@code message} nulo, la procesa la pasada legada. */
  protected long transition(String type, int version, String from, String to) {
    var payload =
        JSON.createObjectNode()
            .put("type", type)
            .put("orderId", id.toString())
            .put("aggregateVersion", version)
            .put("occurredAt", AT.plusSeconds(version).toString())
            .put("fromStatus", from)
            .put("toStatus", to);
    return append(type, version, JSON.writeValueAsString(payload));
  }

  protected long append(String type, int version, String payload) {
    return jdbc.queryForObject(
        """
        insert into outbox_event
        (aggregate_id, aggregate_version, event_type, payload, occurred_at, created_at)
        values (?, ?, ?, ?::jsonb, ?, now() - interval '3 seconds') returning id
        """,
        Long.class,
        id,
        version,
        type,
        payload,
        java.sql.Timestamp.from(AT.plusSeconds(version)));
  }

  /** Publica un evento de integración por el topic: lo consume el listener del grupo. */
  protected long publish(
      UUID orderId,
      int aggregateVersion,
      String eventType,
      Instant occurredAt,
      ObjectNode payload) {
    String message =
        JSON.createObjectNode()
            .put("eventId", UUID.randomUUID().toString())
            .put("type", eventType)
            .put("version", 1)
            .put("occurredAt", occurredAt.toString())
            .put("orderId", orderId.toString())
            .put("aggregateVersion", aggregateVersion)
            .set("payload", payload)
            .toString();
    return jdbc.queryForObject(
        """
        insert into outbox_event
        (aggregate_id, aggregate_version, event_type, payload, occurred_at, message)
        values (?, ?, ?, '{}'::jsonb, ?, cast(? as jsonb)) returning id
        """,
        Long.class,
        orderId,
        aggregateVersion,
        eventType,
        java.sql.Timestamp.from(occurredAt),
        message);
  }

  protected void publishPendingEvents() {
    Awaitility.await()
        .atMost(Duration.ofSeconds(30))
        .until(
            () -> {
              relay.publishPending();
              return jdbc.queryForObject(
                      """
                      select count(*) from outbox_event
                      where message is not null and published_at is null
                      """,
                      Long.class)
                  == 0L;
            });
  }

  protected MessageListenerContainer listener(String id) {
    MessageListenerContainer container = listeners.getListenerContainer(id);
    if (container == null) {
      throw new IllegalStateException("Unknown listener container: " + id);
    }
    return container;
  }

  protected void stopListener(String id) {
    MessageListenerContainer container = listener(id);
    container.stop();
    Awaitility.await().atMost(Duration.ofSeconds(10)).until(() -> !container.isRunning());
  }

  protected void startListener(String id) {
    MessageListenerContainer container = listener(id);
    container.start();
    Awaitility.await().atMost(Duration.ofSeconds(10)).until(container::isRunning);
  }

  /**
   * Publica un OrderPlaced directamente en una partición, para controlar el orden y el bloqueo de
   * la misma partición sin depender del reparto del relay.
   */
  protected void publishRawOrderPlaced(int partition, UUID orderId, Instant occurredAt) {
    ObjectNode payload =
        JSON.createObjectNode()
            .put("customerId", customer.toString())
            .put("customerName", "Ana")
            .put("placedAt", occurredAt.toString());
    payload
        .putArray("lines")
        .addObject()
        .put("productId", product.toString())
        .put("quantity", 3)
        .put("productName", "Producto");
    String message =
        JSON.createObjectNode()
            .put("eventId", UUID.randomUUID().toString())
            .put("type", "OrderPlaced")
            .put("version", 1)
            .put("occurredAt", occurredAt.toString())
            .put("orderId", orderId.toString())
            .put("aggregateVersion", 1)
            .set("payload", payload)
            .toString();
    publishRaw(partition, orderId.toString(), message.getBytes(StandardCharsets.UTF_8));
  }

  protected void publishRaw(int partition, String key, byte[] value) {
    Properties properties = new Properties();
    properties.put(
        ProducerConfig.BOOTSTRAP_SERVERS_CONFIG,
        String.join(",", kafkaConnectionDetails.getBootstrapServers()));
    properties.put(ProducerConfig.KEY_SERIALIZER_CLASS_CONFIG, StringSerializer.class);
    properties.put(ProducerConfig.VALUE_SERIALIZER_CLASS_CONFIG, ByteArraySerializer.class);
    try (KafkaProducer<String, byte[]> producer = new KafkaProducer<>(properties)) {
      producer
          .send(new ProducerRecord<>(ORDER_EVENTS_TOPIC, partition, key, value))
          .get(10, TimeUnit.SECONDS);
    } catch (InterruptedException interrupted) {
      Thread.currentThread().interrupt();
      throw new IllegalStateException("Interrupted while publishing", interrupted);
    } catch (ExecutionException | TimeoutException failed) {
      throw new IllegalStateException("Could not publish event", failed);
    }
  }

  protected Optional<ConsumerRecord<String, byte[]>> awaitDlt(String key, Duration timeout) {
    Properties properties = new Properties();
    properties.put(
        ProducerConfig.BOOTSTRAP_SERVERS_CONFIG,
        String.join(",", kafkaConnectionDetails.getBootstrapServers()));
    properties.put(ConsumerConfig.GROUP_ID_CONFIG, "order-dlt-" + UUID.randomUUID());
    properties.put(ConsumerConfig.AUTO_OFFSET_RESET_CONFIG, "earliest");
    properties.put(ConsumerConfig.KEY_DESERIALIZER_CLASS_CONFIG, StringDeserializer.class);
    properties.put(ConsumerConfig.VALUE_DESERIALIZER_CLASS_CONFIG, ByteArrayDeserializer.class);
    try (KafkaConsumer<String, byte[]> consumer = new KafkaConsumer<>(properties)) {
      consumer.subscribe(List.of(ORDER_EVENTS_DLT));
      long deadline = System.nanoTime() + timeout.toNanos();
      while (System.nanoTime() < deadline) {
        for (ConsumerRecord<String, byte[]> record : consumer.poll(Duration.ofMillis(500))) {
          if (key.equals(record.key())) {
            return Optional.of(record);
          }
        }
      }
      return Optional.empty();
    }
  }

  protected void resetGroup(String group) throws Exception {
    try (Admin admin = Admin.create(kafkaAdmin.getConfigurationProperties())) {
      List<TopicPartition> partitions =
          admin
              .describeTopics(List.of(ORDER_EVENTS_TOPIC))
              .allTopicNames()
              .get()
              .get(ORDER_EVENTS_TOPIC)
              .partitions()
              .stream()
              .map(partition -> new TopicPartition(ORDER_EVENTS_TOPIC, partition.partition()))
              .toList();
      var offsets =
          partitions.stream()
              .collect(
                  java.util.stream.Collectors.toMap(
                      partition -> partition, partition -> new OffsetAndMetadata(0)));
      admin.alterConsumerGroupOffsets(group, offsets).all().get();
    }
  }

  protected void setDltMaxMessageBytes(String value) throws Exception {
    try (Admin admin = Admin.create(kafkaAdmin.getConfigurationProperties())) {
      ConfigResource resource = new ConfigResource(ConfigResource.Type.TOPIC, ORDER_EVENTS_DLT);
      admin
          .incrementalAlterConfigs(
              Map.of(
                  resource,
                  List.of(
                      new AlterConfigOp(
                          new ConfigEntry("max.message.bytes", value), AlterConfigOp.OpType.SET))))
          .all()
          .get();
    }
  }

  protected OrderProjectionEvent placedEvent(UUID orderId, UUID owner, Instant occurredAt) {
    return new OrderProjectionEvent(
        new OrderProjectionEvent.Header("order.placed.v1", orderId, 1, occurredAt),
        OrderStatus.PENDING,
        java.util.Optional.of(
            new OrderProjectionEvent.Snapshot(
                owner,
                "Ana",
                occurredAt,
                List.of(new OrderProjectionEvent.Line(product, 3, "Producto")),
                false)),
        java.util.Optional.empty());
  }
}
