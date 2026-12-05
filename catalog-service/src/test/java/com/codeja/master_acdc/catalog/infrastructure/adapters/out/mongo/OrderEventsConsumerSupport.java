package com.codeja.master_acdc.catalog.infrastructure.adapters.out.mongo;

import static org.assertj.core.api.Assertions.assertThat;

import com.codeja.master_acdc.IntegrationTest;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Properties;
import java.util.UUID;
import java.util.concurrent.TimeUnit;
import org.apache.kafka.clients.admin.NewTopic;
import org.apache.kafka.clients.consumer.ConsumerConfig;
import org.apache.kafka.clients.consumer.ConsumerRecord;
import org.apache.kafka.clients.consumer.KafkaConsumer;
import org.apache.kafka.clients.producer.KafkaProducer;
import org.apache.kafka.clients.producer.ProducerConfig;
import org.apache.kafka.clients.producer.ProducerRecord;
import org.apache.kafka.common.serialization.ByteArrayDeserializer;
import org.apache.kafka.common.serialization.ByteArraySerializer;
import org.apache.kafka.common.serialization.StringDeserializer;
import org.apache.kafka.common.serialization.StringSerializer;
import org.awaitility.Awaitility;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.kafka.autoconfigure.KafkaConnectionDetails;
import org.springframework.data.mongodb.core.MongoTemplate;
import org.springframework.kafka.core.KafkaAdmin;
import tools.jackson.databind.json.JsonMapper;

/** Preparación y comprobación del consumo real de {@code ordering.order-events} en Catálogo. */
abstract class OrderEventsConsumerSupport extends IntegrationTest {
  static final String TOPIC = "ordering.order-events";
  static final String DLT = "ordering.order-events-dlt";
  static final Instant OCCURRED_AT = Instant.parse("2026-12-03T10:15:30Z");

  @Autowired MongoTemplate mongo;
  @Autowired KafkaConnectionDetails kafkaConnectionDetails;
  @Autowired KafkaAdmin kafkaAdmin;

  final JsonMapper json = JsonMapper.builder().build();

  void awaitReserved(UUID productId, long reserved) {
    Awaitility.await()
        .atMost(Duration.ofSeconds(60))
        .untilAsserted(() -> assertThat(document(productId).reserved()).isEqualTo(reserved));
  }

  void assertNoView(UUID productId) {
    assertThat(mongo.findById(productId, ProductSalesDocument.class)).isNull();
  }

  ProductSalesDocument document(UUID productId) {
    ProductSalesDocument document = mongo.findById(productId, ProductSalesDocument.class);
    assertThat(document).isNotNull();
    return document;
  }

  KafkaProducer<String, byte[]> producer() {
    Properties properties = new Properties();
    properties.put(
        ProducerConfig.BOOTSTRAP_SERVERS_CONFIG,
        String.join(",", kafkaConnectionDetails.getBootstrapServers()));
    properties.put(ProducerConfig.KEY_SERIALIZER_CLASS_CONFIG, StringSerializer.class);
    properties.put(ProducerConfig.VALUE_SERIALIZER_CLASS_CONFIG, ByteArraySerializer.class);
    return new KafkaProducer<>(properties);
  }

  KafkaConsumer<String, byte[]> dltConsumer() {
    Properties properties = new Properties();
    properties.put(
        ProducerConfig.BOOTSTRAP_SERVERS_CONFIG,
        String.join(",", kafkaConnectionDetails.getBootstrapServers()));
    properties.put("group.id", "catalog-dlt-" + UUID.randomUUID());
    properties.put("auto.offset.reset", "earliest");
    properties.put(ConsumerConfig.KEY_DESERIALIZER_CLASS_CONFIG, StringDeserializer.class);
    properties.put(ConsumerConfig.VALUE_DESERIALIZER_CLASS_CONFIG, ByteArrayDeserializer.class);
    return new KafkaConsumer<>(properties);
  }

  Optional<ConsumerRecord<String, byte[]>> awaitDlt(String key, Duration timeout) {
    try (KafkaConsumer<String, byte[]> consumer = dltConsumer()) {
      consumer.subscribe(List.of(DLT));
      long deadline = System.nanoTime() + timeout.toNanos();
      while (System.nanoTime() < deadline) {
        List<ConsumerRecord<String, byte[]>> records = new ArrayList<>();
        consumer.poll(Duration.ofMillis(500)).forEach(records::add);
        Optional<ConsumerRecord<String, byte[]>> match =
            records.stream().filter(record -> key.equals(record.key())).findFirst();
        if (match.isPresent()) {
          return match;
        }
      }
      return Optional.empty();
    }
  }

  List<ConsumerRecord<String, byte[]>> awaitDltCopies(String key) {
    try (KafkaConsumer<String, byte[]> consumer = dltConsumer()) {
      consumer.subscribe(List.of(DLT));
      List<ConsumerRecord<String, byte[]>> matches = new ArrayList<>();
      long deadline = System.nanoTime() + Duration.ofSeconds(30).toNanos();
      long grace = Long.MAX_VALUE;
      while (System.nanoTime() < deadline) {
        consumer
            .poll(Duration.ofMillis(200))
            .forEach(
                record -> {
                  if (key.equals(record.key())) {
                    matches.add(record);
                  }
                });
        if (!matches.isEmpty() && grace == Long.MAX_VALUE) {
          grace = System.nanoTime() + Duration.ofSeconds(2).toNanos();
        }
        if (System.nanoTime() >= grace) {
          return List.copyOf(matches);
        }
      }
      return List.copyOf(matches);
    }
  }

  void send(KafkaProducer<String, byte[]> producer, String key, byte[] value) throws Exception {
    kafkaAdmin.createOrModifyTopics(new NewTopic(TOPIC, 6, (short) 1));
    producer.send(new ProducerRecord<>(TOPIC, key, value)).get(10, TimeUnit.SECONDS);
  }

  void send(KafkaProducer<String, byte[]> producer, int partition, String key, byte[] value)
      throws Exception {
    kafkaAdmin.createOrModifyTopics(new NewTopic(TOPIC, 6, (short) 1));
    producer.send(new ProducerRecord<>(TOPIC, partition, key, value)).get(10, TimeUnit.SECONDS);
  }

  byte[] orderPlaced(UUID eventId, UUID productId, int quantity) {
    return orderPlaced(eventId, productId, quantity, 1);
  }

  byte[] orderPlaced(UUID eventId, UUID productId, int quantity, int version) {
    return envelope(eventId, "OrderPlaced", version, placedPayload(productId, quantity));
  }

  byte[] unknownType(UUID eventId, UUID productId) {
    return envelope(eventId, "OrderImported", 1, linesPayload(productId, 1));
  }

  byte[] cancelled(UUID eventId, UUID productId, String fromStatus) {
    return envelope(
        eventId,
        "OrderCancelled",
        1,
        Map.of(
            "fromStatus",
            fromStatus,
            "toStatus",
            "CANCELLED",
            "lines",
            List.of(line(productId, 1))));
  }

  byte[] rejected(UUID eventId, UUID productId, int quantity) {
    return envelope(
        eventId,
        "OrderRejected",
        1,
        Map.of(
            "fromStatus",
            "PENDING",
            "toStatus",
            "REJECTED",
            "sagaId",
            UUID.randomUUID().toString(),
            "reason",
            "INSUFFICIENT_STOCK",
            "lines",
            List.of(line(productId, quantity))));
  }

  private Map<String, Object> placedPayload(UUID productId, int quantity) {
    return Map.of(
        "customerId",
        UUID.randomUUID().toString(),
        "customerName",
        "Cliente Ejemplo",
        "placedAt",
        OCCURRED_AT.toString(),
        "lines",
        List.of(line(productId, quantity)));
  }

  private Map<String, Object> linesPayload(UUID productId, int quantity) {
    return Map.of("lines", List.of(line(productId, quantity)));
  }

  private Map<String, Object> line(UUID productId, int quantity) {
    return Map.of(
        "productId", productId.toString(), "quantity", quantity, "productName", "Teclado");
  }

  private byte[] envelope(UUID eventId, String type, int version, Map<String, Object> payload) {
    Map<String, Object> event =
        Map.of(
            "eventId",
            eventId.toString(),
            "type",
            type,
            "version",
            version,
            "occurredAt",
            OCCURRED_AT.toString(),
            "orderId",
            UUID.randomUUID().toString(),
            "aggregateVersion",
            1,
            "payload",
            payload);
    return json.writeValueAsBytes(event);
  }
}
