package com.codeja.master_acdc.catalog.infrastructure.adapters.out.mongo;

import static org.assertj.core.api.Assertions.assertThat;

import com.codeja.master_acdc.IntegrationTest;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Properties;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.stream.IntStream;
import org.apache.kafka.clients.admin.NewTopic;
import org.apache.kafka.clients.producer.KafkaProducer;
import org.apache.kafka.clients.producer.ProducerConfig;
import org.apache.kafka.clients.producer.ProducerRecord;
import org.apache.kafka.common.serialization.ByteArraySerializer;
import org.apache.kafka.common.serialization.StringSerializer;
import org.awaitility.Awaitility;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.kafka.autoconfigure.KafkaConnectionDetails;
import org.springframework.data.mongodb.core.MongoTemplate;
import org.springframework.kafka.core.KafkaAdmin;
import tools.jackson.databind.json.JsonMapper;

class ProductSalesViewIdempotencyIT extends IntegrationTest {
  private static final String TOPIC = "ordering.order-events";
  private static final Instant OCCURRED_AT = Instant.parse("2026-12-03T10:15:30Z");

  @Autowired private MongoTemplate mongo;
  @Autowired private KafkaConnectionDetails kafkaConnectionDetails;
  @Autowired private KafkaAdmin kafkaAdmin;

  private final JsonMapper json = JsonMapper.builder().build();

  @Test
  @DisplayName("El mismo evento dos veces aplica una sola vez")
  void should_apply_once_when_same_event_is_delivered_twice() throws Exception {
    UUID duplicatedProduct = UUID.randomUUID();
    UUID duplicatedEvent = UUID.randomUUID();
    UUID sentinelProduct = UUID.randomUUID();
    UUID sentinelEvent = UUID.randomUUID();
    String key = UUID.randomUUID().toString();
    byte[] duplicated = orderPlaced(duplicatedEvent, duplicatedProduct, 2);
    byte[] sentinel = orderPlaced(sentinelEvent, sentinelProduct, 1);

    try (KafkaProducer<String, byte[]> producer = producer()) {
      send(producer, key, duplicated);
      send(producer, key, duplicated);
      send(producer, key, sentinel);
    }

    Awaitility.await()
        .atMost(Duration.ofSeconds(30))
        .untilAsserted(() -> assertThat(document(sentinelProduct)).isNotNull());
    ProductSalesDocument duplicate = document(duplicatedProduct);
    assertThat(duplicate.unitsSold()).isZero();
    assertThat(duplicate.reserved()).isEqualTo(2);
    assertThat(duplicate.appliedEvents()).containsExactly(duplicatedEvent);
  }

  @Test
  @DisplayName("El mismo reembolso dos veces aplica una sola vez")
  void should_apply_refund_once_when_same_refund_is_delivered_twice() throws Exception {
    UUID refundedProduct = UUID.randomUUID();
    UUID refundEvent = UUID.randomUUID();
    UUID sentinelProduct = UUID.randomUUID();
    String key = UUID.randomUUID().toString();
    mongo.save(new ProductSalesDocument(refundedProduct, 5, 0, OCCURRED_AT, List.of()));
    byte[] refunded = orderRefunded(refundEvent, refundedProduct, 2);
    byte[] sentinel = orderPlaced(UUID.randomUUID(), sentinelProduct, 1);

    try (KafkaProducer<String, byte[]> producer = producer()) {
      send(producer, key, refunded);
      send(producer, key, refunded);
      send(producer, key, sentinel);
    }

    Awaitility.await()
        .atMost(Duration.ofSeconds(30))
        .untilAsserted(() -> assertThat(document(sentinelProduct)).isNotNull());
    ProductSalesDocument document = document(refundedProduct);
    assertThat(document.unitsSold()).isEqualTo(3);
    assertThat(document.appliedEvents()).containsExactly(refundEvent);
  }

  @Test
  @DisplayName("El mismo evento desde dos hilos aplica una sola vez")
  void should_apply_once_when_same_event_is_projected_from_two_threads() throws Exception {
    UUID productId = UUID.randomUUID();
    UUID eventId = UUID.randomUUID();
    ProductSalesViewMongoAdapter adapter = new ProductSalesViewMongoAdapter(mongo);
    ExecutorService executor = Executors.newFixedThreadPool(2);
    try {
      CountDownLatch start = new CountDownLatch(1);
      List<Future<Integer>> results =
          IntStream.range(0, 2)
              .mapToObj(
                  ignored ->
                      executor.submit(
                          () -> {
                            start.await();
                            adapter.recordReservation(productId, 2, eventId, OCCURRED_AT);
                            return 0;
                          }))
              .toList();
      start.countDown();
      for (Future<Integer> result : results) {
        result.get(10, TimeUnit.SECONDS);
      }
    } finally {
      executor.shutdownNow();
    }

    ProductSalesDocument document = document(productId);
    assertThat(document.unitsSold()).isZero();
    assertThat(document.reserved()).isEqualTo(2);
    assertThat(document.appliedEvents()).containsExactly(eventId);
  }

  @Test
  @DisplayName("Rechazo duplicado libera una sola vez")
  void should_release_once_when_same_rejection_is_projected_from_two_threads() throws Exception {
    UUID productId = UUID.randomUUID();
    UUID eventId = UUID.randomUUID();
    mongo.save(new ProductSalesDocument(productId, 3, 2, OCCURRED_AT, List.of()));
    ProductSalesViewMongoAdapter adapter = new ProductSalesViewMongoAdapter(mongo);
    ExecutorService executor = Executors.newFixedThreadPool(2);
    try {
      CountDownLatch start = new CountDownLatch(1);
      List<Future<Integer>> results =
          IntStream.range(0, 2)
              .mapToObj(
                  ignored ->
                      executor.submit(
                          () -> {
                            start.await();
                            adapter.releaseReservation(productId, 2, eventId, OCCURRED_AT);
                            return 0;
                          }))
              .toList();
      start.countDown();
      for (Future<Integer> result : results) {
        result.get(10, TimeUnit.SECONDS);
      }
    } finally {
      executor.shutdownNow();
    }

    ProductSalesDocument document = document(productId);
    assertThat(document.unitsSold()).isEqualTo(3);
    assertThat(document.reserved()).isZero();
    assertThat(document.appliedEvents()).containsExactly(eventId);
  }

  private ProductSalesDocument document(UUID productId) {
    return mongo.findById(productId, ProductSalesDocument.class);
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

  private void send(KafkaProducer<String, byte[]> producer, String key, byte[] value)
      throws Exception {
    kafkaAdmin.createOrModifyTopics(new NewTopic(TOPIC, 6, (short) 1));
    producer.send(new ProducerRecord<>(TOPIC, key, value)).get(10, TimeUnit.SECONDS);
  }

  private byte[] orderRefunded(UUID eventId, UUID productId, int quantity) {
    Map<String, Object> event =
        Map.of(
            "eventId",
            eventId.toString(),
            "type",
            "OrderRefunded",
            "version",
            1,
            "occurredAt",
            OCCURRED_AT.toString(),
            "orderId",
            UUID.randomUUID().toString(),
            "aggregateVersion",
            4,
            "payload",
            Map.of(
                "fromStatus",
                "PAID",
                "toStatus",
                "REFUNDED",
                "lines",
                List.of(Map.of("productId", productId.toString(), "quantity", quantity))));
    return json.writeValueAsBytes(event);
  }

  private byte[] orderPlaced(UUID eventId, UUID productId, int quantity) {
    Map<String, Object> event =
        Map.of(
            "eventId",
            eventId.toString(),
            "type",
            "OrderPlaced",
            "version",
            1,
            "occurredAt",
            OCCURRED_AT.toString(),
            "orderId",
            UUID.randomUUID().toString(),
            "aggregateVersion",
            1,
            "payload",
            Map.of(
                "customerId",
                UUID.randomUUID().toString(),
                "customerName",
                "Cliente Ejemplo",
                "placedAt",
                OCCURRED_AT.toString(),
                "lines",
                List.of(
                    Map.of(
                        "productId",
                        productId.toString(),
                        "quantity",
                        quantity,
                        "productName",
                        "Teclado"))));
    return json.writeValueAsBytes(event);
  }
}
