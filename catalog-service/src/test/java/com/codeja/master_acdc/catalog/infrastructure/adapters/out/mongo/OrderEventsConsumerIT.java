package com.codeja.master_acdc.catalog.infrastructure.adapters.out.mongo;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;

import com.codeja.master_acdc.IntegrationTest;
import com.codeja.master_acdc.catalog.domain.port.ProductSalesView;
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
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean;
import tools.jackson.databind.json.JsonMapper;

class OrderEventsConsumerIT extends IntegrationTest {
  private static final String TOPIC = "ordering.order-events";
  private static final String DLT = "ordering.order-events-dlt";
  private static final Instant OCCURRED_AT = Instant.parse("2026-12-03T10:15:30Z");

  @Autowired private MongoTemplate mongo;
  @Autowired private KafkaConnectionDetails kafkaConnectionDetails;
  @Autowired private KafkaAdmin kafkaAdmin;
  @MockitoSpyBean private ProductSalesView spiedProductSalesView;

  private final JsonMapper json = JsonMapper.builder().build();

  @Test
  @DisplayName("JSON inválido va al topic de fallos sin reintentos")
  void should_send_invalid_json_to_dlt_when_message_is_unreadable() throws Exception {
    String key = UUID.randomUUID().toString();
    byte[] invalid = "{not valid json".getBytes(StandardCharsets.UTF_8);
    UUID validProduct = UUID.randomUUID();
    UUID validEvent = UUID.randomUUID();

    try (KafkaProducer<String, byte[]> producer = producer()) {
      send(producer, key, invalid);
      send(producer, key, orderPlaced(validEvent, validProduct, 1));
    }

    Optional<ConsumerRecord<String, byte[]>> deadLetter = awaitDlt(key, Duration.ofSeconds(30));
    assertThat(deadLetter).isPresent();
    assertThat(deadLetter.orElseThrow().value()).isEqualTo(invalid);
    Awaitility.await()
        .atMost(Duration.ofSeconds(30))
        .untilAsserted(() -> assertThat(document(validProduct).reserved()).isEqualTo(1L));
  }

  @Test
  @DisplayName("Versión de contrato distinta de 1 va al topic de fallos sin reintentos")
  void should_send_unsupported_version_to_dlt_when_contract_version_is_not_one() throws Exception {
    String key = UUID.randomUUID().toString();
    UUID productId = UUID.randomUUID();

    try (KafkaProducer<String, byte[]> producer = producer()) {
      send(producer, key, orderPlaced(UUID.randomUUID(), productId, 1, 99));
    }

    assertThat(awaitDlt(key, Duration.ofSeconds(30))).isPresent();
    assertThat(mongo.findById(productId, ProductSalesDocument.class)).isNull();
  }

  @Test
  @DisplayName("Fallo transitorio se reintenta y aplica una sola vez")
  void should_apply_once_when_storage_fails_on_first_attempt() throws Exception {
    UUID productId = UUID.randomUUID();
    UUID eventId = UUID.randomUUID();
    doThrow(new IllegalStateException("transient storage failure"))
        .doCallRealMethod()
        .when(spiedProductSalesView)
        .recordReservation(any(), anyInt(), any(), any());

    String key = UUID.randomUUID().toString();
    try (KafkaProducer<String, byte[]> producer = producer()) {
      send(producer, key, orderPlaced(eventId, productId, 2));
    }

    Awaitility.await()
        .atMost(Duration.ofSeconds(30))
        .untilAsserted(() -> assertThat(document(productId).reserved()).isEqualTo(2L));
    verify(spiedProductSalesView, times(2)).recordReservation(any(), anyInt(), any(), any());
  }

  @Test
  @DisplayName("Un tipo desconocido no cambia la vista")
  void should_ignore_unknown_type_when_event_type_is_not_known() throws Exception {
    String key = UUID.randomUUID().toString();
    UUID ignoredProduct = UUID.randomUUID();
    UUID sentinelProduct = UUID.randomUUID();

    try (KafkaProducer<String, byte[]> producer = producer()) {
      send(producer, key, unknownType(UUID.randomUUID(), ignoredProduct));
      send(producer, key, orderPlaced(UUID.randomUUID(), sentinelProduct, 1));
    }

    Awaitility.await()
        .atMost(Duration.ofSeconds(30))
        .untilAsserted(() -> assertThat(document(sentinelProduct).reserved()).isEqualTo(1L));
    assertThat(mongo.findById(ignoredProduct, ProductSalesDocument.class)).isNull();
    assertThat(awaitDlt(key, Duration.ofSeconds(2))).isEmpty();
  }

  private ProductSalesDocument document(UUID productId) {
    ProductSalesDocument document = mongo.findById(productId, ProductSalesDocument.class);
    assertThat(document).isNotNull();
    return document;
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
    properties.put("group.id", "catalog-dlt-" + UUID.randomUUID());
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

  private byte[] orderPlaced(UUID eventId, UUID productId, int quantity) {
    return orderPlaced(eventId, productId, quantity, 1);
  }

  private byte[] orderPlaced(UUID eventId, UUID productId, int quantity, int version) {
    return envelope(eventId, "OrderPlaced", version, placedPayload(productId, quantity));
  }

  private byte[] unknownType(UUID eventId, UUID productId) {
    return envelope(eventId, "OrderRefunded", 1, linesPayload(productId, 1));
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
