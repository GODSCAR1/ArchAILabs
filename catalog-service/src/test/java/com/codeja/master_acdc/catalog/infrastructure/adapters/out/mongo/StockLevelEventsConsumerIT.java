package com.codeja.master_acdc.catalog.infrastructure.adapters.out.mongo;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.argThat;
import static org.mockito.Mockito.atLeast;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;

import com.codeja.master_acdc.IntegrationTest;
import com.codeja.master_acdc.catalog.domain.model.Category;
import com.codeja.master_acdc.catalog.domain.model.ProductDetail;
import com.codeja.master_acdc.catalog.domain.model.ProductRating;
import com.codeja.master_acdc.catalog.domain.model.ProductStatus;
import com.codeja.master_acdc.catalog.domain.model.StockLevel;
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
import java.util.concurrent.atomic.AtomicBoolean;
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
import org.springframework.dao.DataAccessResourceFailureException;
import org.springframework.data.mongodb.core.MongoTemplate;
import org.springframework.kafka.core.KafkaAdmin;
import org.springframework.kafka.support.KafkaHeaders;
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

    List<ConsumerRecord<String, byte[]>> copies = awaitDltCopies(key);
    assertThat(copies).hasSize(1);
    assertThat(copies.getFirst().value()).isEqualTo(invalid);
    Awaitility.await()
        .atMost(Duration.ofSeconds(30))
        .untilAsserted(() -> assertThat(view(productId).availableStock()).isEqualTo(4));
  }

  @Test
  @DisplayName("Mongo caído no manda eventos de stock al topic de fallos y al volver se proyectan")
  void should_retry_without_dlt_when_storage_is_down_and_project_after_recovery() throws Exception {
    UUID productId = UUID.randomUUID();
    UUID sentinelProduct = UUID.randomUUID();
    insertProduct(productId);
    insertProduct(sentinelProduct);
    byte[] event = stockLevel(productId, 4, 2);
    AtomicBoolean storageDown = new AtomicBoolean(true);
    stubStorageFailure(storageDown);

    try {
      sendToPartition0(event, productId.toString());
      awaitAttempts();
      sendToPartition0(stockLevel(sentinelProduct, 8, 2), sentinelProduct.toString());

      assertThat(awaitDlt(productId.toString(), Duration.ofSeconds(2))).isEmpty();
      assertStock(productId, 5, null);
      assertStock(sentinelProduct, 5, null);

      storageDown.set(false);
      awaitStock(productId, 4, 2);
      awaitStock(sentinelProduct, 8, 2);

      sendToPartition0(event, productId.toString());
      sendToPartition0(stockLevel(sentinelProduct, 9, 3), sentinelProduct.toString());
      awaitStock(sentinelProduct, 9, 3);
      assertStock(productId, 4, 2L);
      assertThat(awaitDlt(productId.toString(), Duration.ofSeconds(2))).isEmpty();
    } finally {
      storageDown.set(false);
    }
  }

  @Test
  @DisplayName("Rechazos del mapper de stock van al topic de fallos sin reintentos")
  void should_send_mapper_rejections_to_dlt_when_contract_is_not_supported() throws Exception {
    UUID versionProduct = UUID.randomUUID();
    UUID mismatchedProduct = UUID.randomUUID();
    UUID validProduct = UUID.randomUUID();
    insertProduct(versionProduct);
    insertProduct(mismatchedProduct);
    insertProduct(validProduct);
    String versionKey = versionProduct.toString();
    String mismatchedKey = UUID.randomUUID().toString();
    byte[] unsupportedVersion = stockLevel(versionProduct, 4, 2, 99);
    byte[] mismatched = stockLevel(mismatchedProduct, 4, 2);

    try (KafkaProducer<String, byte[]> producer = producer()) {
      send(producer, 0, versionKey, unsupportedVersion);
      send(producer, 0, mismatchedKey, mismatched);
      send(producer, 0, validProduct.toString(), stockLevel(validProduct, 7, 3));
    }

    List<ConsumerRecord<String, byte[]>> rejectedVersion = awaitDltCopies(versionKey);
    assertThat(rejectedVersion).hasSize(1);
    assertThat(json.readTree(rejectedVersion.getFirst().value()))
        .isEqualTo(json.readTree(unsupportedVersion));
    List<ConsumerRecord<String, byte[]>> rejectedKey = awaitDltCopies(mismatchedKey);
    assertThat(rejectedKey).hasSize(1);
    assertThat(json.readTree(rejectedKey.getFirst().value())).isEqualTo(json.readTree(mismatched));

    assertStock(versionProduct, 5, null);
    assertStock(mismatchedProduct, 5, null);
    awaitStock(validProduct, 7, 3);
    verify(spiedStock, times(1)).update(any());
  }

  @Test
  @DisplayName("Fallo inesperado de stock va al DLT tras tres reintentos y continúa la partición")
  void should_send_unexpected_stock_failure_to_dlt_when_four_failures_occur() throws Exception {
    UUID productId = UUID.randomUUID();
    UUID sentinelProduct = UUID.randomUUID();
    insertProduct(productId);
    insertProduct(sentinelProduct);
    byte[] event = stockLevel(productId, 4, 2);
    stubUnexpectedFailure(productId);

    sendToPartition0(event, productId.toString());
    sendToPartition0(stockLevel(sentinelProduct, 8, 2), sentinelProduct.toString());

    List<ConsumerRecord<String, byte[]>> copies = awaitDltCopies(productId.toString());
    assertThat(copies).hasSize(1);
    ConsumerRecord<String, byte[]> copy = copies.getFirst();
    assertThat(copy.partition()).isZero();
    assertThat(copy.headers().lastHeader(KafkaHeaders.DLT_ORIGINAL_TOPIC).value())
        .isEqualTo(TOPIC.getBytes(StandardCharsets.UTF_8));
    assertThat(json.readTree(copy.value())).isEqualTo(json.readTree(event));

    assertStock(productId, 5, null);
    awaitStock(sentinelProduct, 8, 2);
    verify(spiedStock, times(4))
        .update(
            argThat(
                levels -> levels.stream().anyMatch(level -> level.productId().equals(productId))));
  }

  private void stubUnexpectedFailure(UUID productId) {
    doAnswer(
            invocation -> {
              List<StockLevel> levels = invocation.getArgument(0);
              if (levels.stream().anyMatch(level -> level.productId().equals(productId))) {
                throw new IllegalStateException("unexpected stock failure");
              }
              return invocation.callRealMethod();
            })
        .when(spiedStock)
        .update(any());
  }

  private void stubStorageFailure(AtomicBoolean storageDown) {
    doAnswer(
            invocation -> {
              if (storageDown.get()) {
                throw new DataAccessResourceFailureException("transient storage failure");
              }
              return invocation.callRealMethod();
            })
        .when(spiedStock)
        .update(any());
  }

  private void awaitAttempts() {
    Awaitility.await()
        .atMost(Duration.ofSeconds(60))
        .untilAsserted(() -> verify(spiedStock, atLeast(4)).update(any()));
  }

  private void sendToPartition0(byte[] value, String key) throws Exception {
    try (KafkaProducer<String, byte[]> producer = producer()) {
      send(producer, 0, key, value);
    }
  }

  private void awaitStock(UUID productId, int available, long stockVersion) {
    Awaitility.await()
        .atMost(Duration.ofSeconds(60))
        .untilAsserted(() -> assertStock(productId, available, stockVersion));
  }

  private void assertStock(UUID productId, int available, Long stockVersion) {
    assertThat(view(productId).availableStock()).isEqualTo(available);
    assertThat(view(productId).stockVersion()).isEqualTo(stockVersion);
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

  private List<ConsumerRecord<String, byte[]>> awaitDltCopies(String key) {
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

  private void send(KafkaProducer<String, byte[]> producer, String key, byte[] value)
      throws Exception {
    kafkaAdmin.createOrModifyTopics(new NewTopic(TOPIC, 6, (short) 1));
    producer.send(new ProducerRecord<>(TOPIC, key, value)).get(10, TimeUnit.SECONDS);
  }

  private void send(KafkaProducer<String, byte[]> producer, int partition, String key, byte[] value)
      throws Exception {
    kafkaAdmin.createOrModifyTopics(new NewTopic(TOPIC, 6, (short) 1));
    producer.send(new ProducerRecord<>(TOPIC, partition, key, value)).get(10, TimeUnit.SECONDS);
  }

  private byte[] stockLevel(UUID productId, int available, long stockVersion) {
    return stockLevel(productId, available, stockVersion, 1);
  }

  private byte[] stockLevel(UUID productId, int available, long stockVersion, int version) {
    Map<String, Object> event =
        Map.of(
            "eventId",
            UUID.randomUUID().toString(),
            "type",
            "StockLevelChanged",
            "version",
            version,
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
