package com.codeja.master_acdc.catalog.infrastructure.adapters.out.mongo;

import static org.assertj.core.api.Assertions.assertThat;

import com.codeja.master_acdc.IntegrationTest;
import com.codeja.master_acdc.catalog.application.port.ProductDetailUseCase;
import com.codeja.master_acdc.catalog.application.port.ProjectCatalogStockUseCase;
import com.codeja.master_acdc.catalog.domain.model.Category;
import com.codeja.master_acdc.catalog.domain.model.ProductDetail;
import com.codeja.master_acdc.catalog.domain.model.ProductRating;
import com.codeja.master_acdc.catalog.domain.model.ProductStatus;
import com.codeja.master_acdc.catalog.domain.model.StockLevel;
import com.codeja.master_acdc.catalog.infrastructure.adapters.in.messaging.StockLevelEventsListener;
import java.math.BigDecimal;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Properties;
import java.util.UUID;
import java.util.concurrent.TimeUnit;
import org.apache.kafka.clients.admin.AdminClient;
import org.apache.kafka.clients.admin.AdminClientConfig;
import org.apache.kafka.clients.consumer.ConsumerConfig;
import org.apache.kafka.clients.consumer.ConsumerRecord;
import org.apache.kafka.clients.consumer.KafkaConsumer;
import org.apache.kafka.clients.consumer.OffsetAndMetadata;
import org.apache.kafka.clients.producer.KafkaProducer;
import org.apache.kafka.clients.producer.ProducerConfig;
import org.apache.kafka.clients.producer.ProducerRecord;
import org.apache.kafka.common.TopicPartition;
import org.apache.kafka.common.config.TopicConfig;
import org.apache.kafka.common.serialization.ByteArraySerializer;
import org.apache.kafka.common.serialization.StringDeserializer;
import org.apache.kafka.common.serialization.StringSerializer;
import org.awaitility.Awaitility;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.kafka.autoconfigure.KafkaConnectionDetails;
import org.springframework.cache.CacheManager;
import org.springframework.data.mongodb.core.MongoTemplate;
import org.springframework.data.mongodb.core.query.Criteria;
import org.springframework.data.mongodb.core.query.Query;
import org.springframework.data.mongodb.core.query.Update;
import org.springframework.kafka.config.KafkaListenerEndpointRegistry;
import org.springframework.kafka.core.KafkaAdmin;
import org.springframework.kafka.listener.MessageListenerContainer;
import tools.jackson.databind.json.JsonMapper;

class StockLevelReplayIT extends IntegrationTest {
  private static final String TOPIC = StockLevelEventsListener.STOCK_LEVELS_TOPIC;
  private static final Duration TIMEOUT = Duration.ofSeconds(30);
  private static final Instant OCCURRED_AT = Instant.parse("2026-12-03T10:15:30Z");

  @Autowired private MongoTemplate mongo;
  @Autowired private ProjectCatalogStockUseCase projectStock;
  @Autowired private ProductDetailUseCase productDetail;
  @Autowired private CacheManager cacheManager;
  @Autowired private KafkaConnectionDetails kafkaConnectionDetails;
  @Autowired private KafkaAdmin kafkaAdmin;
  @Autowired private KafkaListenerEndpointRegistry registry;

  private final JsonMapper json = JsonMapper.builder().build();

  @Test
  @DisplayName("Reprocesar el topic no cambia la proyección")
  void should_keep_projection_when_topic_is_replayed() throws Exception {
    UUID productId = UUID.randomUUID();
    ProductDetail product = insertProduct(productId);
    try (KafkaProducer<String, byte[]> producer = producer()) {
      send(TOPIC, producer, productId, stockLevel(productId, 5, 2));
      send(TOPIC, producer, productId, stockLevel(productId, 3, 3));
      send(TOPIC, producer, productId, stockLevel(productId, 0, 4));
    }
    awaitProjection(productId, 0, 4);
    productDetail.findBySku(product.sku());
    var cachedBefore = cacheManager.getCache("products").get(product.sku());
    assertThat(cachedBefore).isNotNull();
    CatalogStockView before = view(productId);
    Map<TopicPartition, Long> end = endOffsets();

    stopStockListener();
    try {
      resetGroupToBeginning();
    } finally {
      startStockListener();
    }
    awaitGroupAt(end);

    assertThat(view(productId).availableStock()).isEqualTo(before.availableStock());
    assertThat(view(productId).stockVersion()).isEqualTo(before.stockVersion());
    assertThat(cacheManager.getCache("products").get(product.sku())).isEqualTo(cachedBefore);
  }

  @Test
  @DisplayName("Reconstrucción desde registros compactados")
  void should_rebuild_from_latest_record_when_topic_is_compacted() throws Exception {
    UUID a = UUID.randomUUID();
    UUID b = UUID.randomUUID();
    insertProduct(a);
    insertProduct(b);
    String compacted = compactedTopic();
    try (KafkaProducer<String, byte[]> producer = producer()) {
      send(compacted, producer, a, stockLevel(a, 2, 3));
      send(compacted, producer, b, stockLevel(b, 8, 3));
    }
    List<StockLevel> latest = recordsFrom(compacted, 2);

    resetProjection(a);
    resetProjection(b);
    latest.forEach(level -> projectStock.project(List.of(level)));

    assertThat(view(a).availableStock()).isEqualTo(2);
    assertThat(view(a).stockVersion()).isEqualTo(3);
    assertThat(view(b).availableStock()).isEqualTo(8);
    assertThat(view(b).stockVersion()).isEqualTo(3);
  }

  @Test
  @DisplayName("Último saldo conservado por producto")
  void should_keep_zero_as_last_balance_when_compacted_topic_is_replayed() throws Exception {
    UUID productId = UUID.randomUUID();
    insertProduct(productId);
    String compacted = compactedTopic();
    try (KafkaProducer<String, byte[]> producer = producer()) {
      send(compacted, producer, productId, stockLevel(productId, 0, 2));
    }
    StockLevel last = recordsFrom(compacted, 1).getFirst();

    resetProjection(productId);
    projectStock.project(List.of(last));

    assertThat(view(productId).availableStock()).isZero();
    assertThat(view(productId).stockVersion()).isEqualTo(2);
  }

  private String compactedTopic() {
    String topic = "inventory.stock-levels-replay-" + UUID.randomUUID();
    kafkaAdmin.createOrModifyTopics(
        new org.apache.kafka.clients.admin.NewTopic(topic, 1, (short) 1)
            .configs(
                Map.of(TopicConfig.CLEANUP_POLICY_CONFIG, TopicConfig.CLEANUP_POLICY_COMPACT)));
    return topic;
  }

  private void stopStockListener() {
    listener().stop();
  }

  private void startStockListener() {
    listener().start();
  }

  private MessageListenerContainer listener() {
    MessageListenerContainer container =
        registry.getListenerContainer(StockLevelEventsListener.STOCK_LEVELS_LISTENER);
    assertThat(container).isNotNull();
    return container;
  }

  private void resetGroupToBeginning() {
    try (KafkaConsumer<String, String> consumer = new KafkaConsumer<>(groupProperties())) {
      List<TopicPartition> partitions = partitions(consumer);
      consumer.assign(partitions);
      consumer.seekToBeginning(partitions);
      consumer.commitSync();
    }
  }

  private List<TopicPartition> partitions(KafkaConsumer<String, String> consumer) {
    return consumer.partitionsFor(TOPIC).stream()
        .map(partition -> new TopicPartition(TOPIC, partition.partition()))
        .toList();
  }

  private Map<TopicPartition, Long> endOffsets() {
    try (KafkaConsumer<String, String> consumer = new KafkaConsumer<>(groupProperties())) {
      List<TopicPartition> partitions = partitions(consumer);
      consumer.assign(partitions);
      return consumer.endOffsets(partitions);
    }
  }

  private void awaitGroupAt(Map<TopicPartition, Long> end) throws Exception {
    Properties properties = new Properties();
    properties.put(
        AdminClientConfig.BOOTSTRAP_SERVERS_CONFIG,
        String.join(",", kafkaConnectionDetails.getBootstrapServers()));
    try (AdminClient admin = AdminClient.create(properties)) {
      Awaitility.await()
          .atMost(TIMEOUT)
          .untilAsserted(
              () -> {
                Map<TopicPartition, OffsetAndMetadata> committed =
                    admin
                        .listConsumerGroupOffsets(StockLevelEventsListener.STOCK_LEVELS_GROUP)
                        .partitionsToOffsetAndMetadata()
                        .get(10, TimeUnit.SECONDS);
                end.forEach(
                    (partition, offset) -> {
                      OffsetAndMetadata committedOffset = committed.get(partition);
                      long position = committedOffset == null ? 0L : committedOffset.offset();
                      assertThat(position).isGreaterThanOrEqualTo(offset);
                    });
              });
    }
  }

  private void awaitProjection(UUID productId, int available, long stockVersion) {
    Awaitility.await()
        .atMost(TIMEOUT)
        .untilAsserted(
            () -> {
              assertThat(view(productId).availableStock()).isEqualTo(available);
              assertThat(view(productId).stockVersion()).isEqualTo(stockVersion);
            });
  }

  private void resetProjection(UUID productId) {
    mongo.updateFirst(
        Query.query(Criteria.where("_id").is(productId)),
        new Update().set("availableStock", 0).set("stockVersion", 0),
        "catalog_products");
  }

  private List<StockLevel> recordsFrom(String topic, int expected) {
    List<StockLevel> levels = new ArrayList<>();
    try (KafkaConsumer<String, String> consumer = new KafkaConsumer<>(replayProperties())) {
      consumer.subscribe(List.of(topic));
      Awaitility.await()
          .atMost(TIMEOUT)
          .untilAsserted(
              () -> {
                consumer
                    .poll(Duration.ofMillis(500))
                    .forEach(record -> levels.add(toLevel(record)));
                assertThat(levels).hasSize(expected);
              });
    }
    return List.copyOf(levels);
  }

  private StockLevel toLevel(ConsumerRecord<String, String> record) {
    var node = json.readTree(record.value());
    return new StockLevel(
        UUID.fromString(node.path("productId").asText()),
        node.path("payload").path("available").asInt(),
        node.path("stockVersion").asLong());
  }

  private Properties groupProperties() {
    Properties properties = consumerProperties(StockLevelEventsListener.STOCK_LEVELS_GROUP);
    properties.put(ConsumerConfig.AUTO_OFFSET_RESET_CONFIG, "earliest");
    return properties;
  }

  private Properties replayProperties() {
    Properties properties = consumerProperties("stock-replay-" + UUID.randomUUID());
    properties.put(ConsumerConfig.AUTO_OFFSET_RESET_CONFIG, "earliest");
    return properties;
  }

  private Properties consumerProperties(String group) {
    Properties properties = new Properties();
    properties.put(
        ConsumerConfig.BOOTSTRAP_SERVERS_CONFIG,
        String.join(",", kafkaConnectionDetails.getBootstrapServers()));
    properties.put(ConsumerConfig.GROUP_ID_CONFIG, group);
    properties.put(ConsumerConfig.KEY_DESERIALIZER_CLASS_CONFIG, StringDeserializer.class);
    properties.put(ConsumerConfig.VALUE_DESERIALIZER_CLASS_CONFIG, StringDeserializer.class);
    properties.put(ConsumerConfig.ENABLE_AUTO_COMMIT_CONFIG, "false");
    return properties;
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

  private void send(
      String topic, KafkaProducer<String, byte[]> producer, UUID productId, byte[] value)
      throws Exception {
    producer
        .send(new ProducerRecord<>(topic, productId.toString(), value))
        .get(10, TimeUnit.SECONDS);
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

  private ProductDetail insertProduct(UUID productId) {
    ProductDetail detail =
        new ProductDetail(
            productId,
            "SKU-" + productId,
            "Camisa",
            189900,
            ProductStatus.ACTIVE,
            new Category(UUID.randomUUID(), "Camisas"),
            5,
            List.of(),
            Map.of("material", "Lino"),
            new ProductRating(new BigDecimal("4.67").setScale(2), 1),
            List.of());
    mongo.insert(CatalogProductMongoMapper.toDocument(detail, Instant.now(), 0));
    return detail;
  }

  private CatalogStockView view(UUID productId) {
    List<CatalogStockView> rows =
        mongo.find(
            Query.query(Criteria.where("_id").is(productId)),
            CatalogStockView.class,
            "catalog_products");
    return rows.isEmpty() ? null : rows.getFirst();
  }
}
