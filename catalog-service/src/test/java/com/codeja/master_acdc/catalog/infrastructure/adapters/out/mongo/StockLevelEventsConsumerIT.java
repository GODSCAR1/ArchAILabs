package com.codeja.master_acdc.catalog.infrastructure.adapters.out.mongo;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;

import com.codeja.master_acdc.IntegrationTest;
import com.codeja.master_acdc.catalog.domain.model.Category;
import com.codeja.master_acdc.catalog.domain.model.ProductDetail;
import com.codeja.master_acdc.catalog.domain.model.ProductRating;
import com.codeja.master_acdc.catalog.domain.model.ProductStatus;
import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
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
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.kafka.autoconfigure.KafkaConnectionDetails;
import org.springframework.data.mongodb.core.MongoTemplate;
import org.springframework.kafka.core.KafkaAdmin;
import tools.jackson.databind.json.JsonMapper;

class StockLevelEventsConsumerIT extends IntegrationTest {
  private static final String TOPIC = "inventory.stock-levels";
  private static final String DLT = "inventory.stock-levels-dlt";
  private static final Instant OCCURRED_AT = Instant.parse("2026-12-03T10:15:30Z");

  @Autowired private MongoTemplate mongo;
  @Autowired private KafkaConnectionDetails kafkaConnectionDetails;
  @Autowired private KafkaAdmin kafkaAdmin;

  private final JsonMapper json = JsonMapper.builder().build();

  @Test
  @DisplayName("JSON inválido de stock no bloquea el siguiente mensaje")
  void should_send_unreadable_stock_to_dlt_when_message_is_not_json() throws Exception {
    UUID productId = UUID.randomUUID();
    insertProduct(productId);
    String key = productId.toString();
    byte[] invalid = "{not valid json".getBytes(StandardCharsets.UTF_8);

    try (KafkaProducer<String, byte[]> producer = producer()) {
      send(producer, key, invalid);
      send(producer, key, stockLevel(productId, 4, 2));
    }

    Optional<ConsumerRecord<String, byte[]>> deadLetter = awaitDlt(key, Duration.ofSeconds(30));
    assertThat(deadLetter).isPresent();
    assertThat(deadLetter.orElseThrow().value()).isEqualTo(invalid);
    Awaitility.await()
        .atMost(Duration.ofSeconds(30))
        .untilAsserted(() -> assertThat(view(productId).availableStock()).isEqualTo(4));
  }

  @Test
  @DisplayName("Agotamiento de reintentos de stock")
  void should_send_to_dlt_when_storage_fails_initial_attempt_and_two_retries() throws Exception {
    UUID productId = UUID.randomUUID();
    insertProduct(productId);
    doThrow(new IllegalStateException("transient storage failure")).when(spiedStock).update(any());
    String key = productId.toString();

    try (KafkaProducer<String, byte[]> producer = producer()) {
      send(producer, key, stockLevel(productId, 4, 2));
    }

    assertThat(awaitDlt(key, Duration.ofSeconds(30))).isPresent();
    assertThat(view(productId).availableStock()).isEqualTo(5);
    assertThat(view(productId).stockVersion()).isNull();
    verify(spiedStock, times(3)).update(any());
  }

  private void insertProduct(UUID productId) {
    UUID category = UUID.randomUUID();
    ProductDetail detail =
        new ProductDetail(
            productId,
            "SKU-" + productId,
            "Camisa",
            189900,
            ProductStatus.ACTIVE,
            new Category(category, "Camisas"),
            5,
            List.of(),
            Map.of("material", "Lino"),
            new ProductRating(new BigDecimal("4.67").setScale(2), 1),
            List.of());
    mongo.insert(CatalogProductMongoMapper.toDocument(detail, Instant.now(), 0));
  }

  private CatalogStockView view(UUID productId) {
    List<CatalogStockView> rows =
        mongo.find(
            org.springframework.data.mongodb.core.query.Query.query(
                org.springframework.data.mongodb.core.query.Criteria.where("_id").is(productId)),
            CatalogStockView.class,
            "catalog_products");
    return rows.isEmpty() ? null : rows.getFirst();
  }

  private KafkaProducer<String, byte[]> producer() {
    Properties properties = new Properties();
    properties.put(
        ProducerConfig.BOOTSTRAP_SERVERS_CONFIG,
        String.join(",", kafkaConnectionDetails.getBootstrapServers()));
    properties.put(ProducerConfig.KEY_SERIALIZER_CLASS_CONFIG, StringSerializer.class);
    properties.put(ProducerConfig.VALUE_SERIALIZER_CLASS_CONFIG, ByteArraySerializer.class);
    return new KafkaProducer<>(properties);
  }

  private KafkaConsumer<String, byte[]> dltConsumer() {
    Properties properties = new Properties();
    properties.put(
        ProducerConfig.BOOTSTRAP_SERVERS_CONFIG,
        String.join(",", kafkaConnectionDetails.getBootstrapServers()));
    properties.put("group.id", "stock-dlt-" + UUID.randomUUID());
    properties.put("auto.offset.reset", "earliest");
    properties.put(ConsumerConfig.KEY_DESERIALIZER_CLASS_CONFIG, StringDeserializer.class);
    properties.put(ConsumerConfig.VALUE_DESERIALIZER_CLASS_CONFIG, ByteArrayDeserializer.class);
    return new KafkaConsumer<>(properties);
  }

  private Optional<ConsumerRecord<String, byte[]>> awaitDlt(String key, Duration timeout) {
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

  private void send(KafkaProducer<String, byte[]> producer, String key, byte[] value)
      throws Exception {
    kafkaAdmin.createOrModifyTopics(new NewTopic(TOPIC, 6, (short) 1));
    producer.send(new ProducerRecord<>(TOPIC, key, value)).get(10, TimeUnit.SECONDS);
  }

  private byte[] stockLevel(UUID productId, int available, long stockVersion) {
    Map<String, Object> event =
        Map.of(
            "eventId",
            UUID.randomUUID().toString(),
            "type",
            "StockLevelChanged",
            "version",
            1,
            "occurredAt",
            OCCURRED_AT.toString(),
            "productId",
            productId.toString(),
            "stockVersion",
            stockVersion,
            "payload",
            Map.of("available", available));
    return json.writeValueAsBytes(event);
  }
}
