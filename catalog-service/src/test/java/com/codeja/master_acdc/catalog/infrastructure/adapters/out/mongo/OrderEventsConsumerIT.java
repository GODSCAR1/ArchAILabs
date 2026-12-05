package com.codeja.master_acdc.catalog.infrastructure.adapters.out.mongo;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.atLeast;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;

import com.codeja.master_acdc.IntegrationTest;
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
import org.apache.kafka.clients.admin.Admin;
import org.apache.kafka.clients.admin.AlterConfigOp;
import org.apache.kafka.clients.admin.ConfigEntry;
import org.apache.kafka.clients.admin.NewTopic;
import org.apache.kafka.clients.consumer.ConsumerConfig;
import org.apache.kafka.clients.consumer.ConsumerRecord;
import org.apache.kafka.clients.consumer.KafkaConsumer;
import org.apache.kafka.clients.producer.KafkaProducer;
import org.apache.kafka.clients.producer.ProducerConfig;
import org.apache.kafka.clients.producer.ProducerRecord;
import org.apache.kafka.common.config.ConfigResource;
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
import tools.jackson.databind.json.JsonMapper;

class OrderEventsConsumerIT extends IntegrationTest {
  private static final String TOPIC = "ordering.order-events";
  private static final String DLT = "ordering.order-events-dlt";
  private static final Instant OCCURRED_AT = Instant.parse("2026-12-03T10:15:30Z");

  @Autowired private MongoTemplate mongo;
  @Autowired private KafkaConnectionDetails kafkaConnectionDetails;
  @Autowired private KafkaAdmin kafkaAdmin;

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

    List<ConsumerRecord<String, byte[]>> copies = awaitDltCopies(key);
    assertThat(copies).hasSize(1);
    assertThat(copies.getFirst().value()).isEqualTo(invalid);
    Awaitility.await()
        .atMost(Duration.ofSeconds(30))
        .untilAsserted(() -> assertThat(document(validProduct).reserved()).isEqualTo(1L));
  }

  @Test
  @DisplayName("Versión de contrato distinta de 1 va al topic de fallos sin reintentos")
  void should_send_unsupported_version_to_dlt_when_contract_version_is_not_one() throws Exception {
    String key = UUID.randomUUID().toString();
    UUID productId = UUID.randomUUID();
    UUID eventId = UUID.randomUUID();
    byte[] unsupportedVersion = orderPlaced(eventId, productId, 1, 99);

    try (KafkaProducer<String, byte[]> producer = producer()) {
      send(producer, key, unsupportedVersion);
    }

    List<ConsumerRecord<String, byte[]>> copies = awaitDltCopies(key);
    assertThat(copies).hasSize(1);
    var deadLetter = json.readTree(copies.getFirst().value());
    assertThat(deadLetter.path("eventId").asText()).isEqualTo(eventId.toString());
    assertThat(deadLetter.path("type").asText()).isEqualTo("OrderPlaced");
    assertThat(deadLetter.path("version").asInt()).isEqualTo(99);
    assertThat(deadLetter.path("payload").path("lines").get(0).path("productId").asText())
        .isEqualTo(productId.toString());
    assertThat(mongo.findById(productId, ProductSalesDocument.class)).isNull();
    verify(spiedProductSalesView, never()).recordReservation(any(), anyInt(), any(), any());
  }

  @Test
  @DisplayName("Cancelación con estado previo no soportado es un fallo permanente")
  void should_send_unsupported_cancellation_to_dlt_when_previous_status_is_not_supported()
      throws Exception {
    String key = UUID.randomUUID().toString();
    UUID productId = UUID.randomUUID();
    UUID eventId = UUID.randomUUID();
    UUID validProduct = UUID.randomUUID();
    byte[] cancelled = cancelled(eventId, productId, "SHIPPED");

    try (KafkaProducer<String, byte[]> producer = producer()) {
      send(producer, key, cancelled);
      send(producer, key, orderPlaced(UUID.randomUUID(), validProduct, 1));
    }

    List<ConsumerRecord<String, byte[]>> copies = awaitDltCopies(key);
    assertThat(copies).hasSize(1);
    var deadLetter = json.readTree(copies.getFirst().value());
    assertThat(deadLetter.path("eventId").asText()).isEqualTo(eventId.toString());
    assertThat(deadLetter.path("type").asText()).isEqualTo("OrderCancelled");
    assertThat(deadLetter.path("payload").path("fromStatus").asText()).isEqualTo("SHIPPED");
    Awaitility.await()
        .atMost(Duration.ofSeconds(30))
        .untilAsserted(() -> assertThat(document(validProduct).reserved()).isEqualTo(1L));
    assertThat(mongo.findById(productId, ProductSalesDocument.class)).isNull();
    verify(spiedProductSalesView, times(1)).recordReservation(any(), anyInt(), any(), any());
  }

  @Test
  @DisplayName("Fallo transitorio se reintenta y aplica una sola vez")
  void should_apply_once_when_storage_fails_on_first_attempt() throws Exception {
    UUID productId = UUID.randomUUID();
    UUID eventId = UUID.randomUUID();
    doAnswer(
            invocation -> {
              throw new DataAccessResourceFailureException("transient storage failure");
            })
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
    assertThat(awaitDlt(key, Duration.ofSeconds(2))).isEmpty();
  }

  @Test
  @DisplayName("Mongo caído no manda pedidos al topic de fallos y al volver se proyectan")
  void should_retry_without_dlt_when_storage_is_down_and_project_after_recovery() throws Exception {
    UUID productId = UUID.randomUUID();
    UUID sentinelProduct = UUID.randomUUID();
    UUID eventId = UUID.randomUUID();
    byte[] event = orderPlaced(eventId, productId, 2);
    AtomicBoolean storageDown = new AtomicBoolean(true);
    stubStorageFailure(storageDown);

    try {
      sendToPartition0(event, productId.toString());
      awaitAttempts();
      sendToPartition0(
          orderPlaced(UUID.randomUUID(), sentinelProduct, 1), sentinelProduct.toString());

      assertThat(awaitDlt(productId.toString(), Duration.ofSeconds(2))).isEmpty();
      assertNoView(productId);
      assertNoView(sentinelProduct);

      storageDown.set(false);
      awaitReserved(productId, 2);
      awaitReserved(sentinelProduct, 1);
      ProductSalesDocument projected = document(productId);
      assertThat(projected.unitsSold()).isZero();
      assertThat(projected.appliedEvents()).containsExactly(eventId);

      UUID afterProduct = UUID.randomUUID();
      sendToPartition0(event, productId.toString());
      sendToPartition0(orderPlaced(UUID.randomUUID(), afterProduct, 1), afterProduct.toString());
      awaitReserved(afterProduct, 1);
      assertThat(document(productId).reserved()).isEqualTo(2);
      assertThat(document(productId).appliedEvents()).containsExactly(eventId);
      assertThat(awaitDlt(productId.toString(), Duration.ofSeconds(2))).isEmpty();
    } finally {
      storageDown.set(false);
    }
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

  @Test
  @DisplayName("Fallo inesperado de ventas va al DLT tras tres reintentos y continúa la partición")
  void should_send_unexpected_sales_failure_to_dlt_when_four_failures_occur() throws Exception {
    UUID productId = UUID.randomUUID();
    UUID sentinelProduct = UUID.randomUUID();
    UUID eventId = UUID.randomUUID();
    byte[] event = orderPlaced(eventId, productId, 2);
    stubUnexpectedFailure(productId);

    sendToPartition0(event, productId.toString());
    sendToPartition0(
        orderPlaced(UUID.randomUUID(), sentinelProduct, 1), sentinelProduct.toString());

    List<ConsumerRecord<String, byte[]>> copies = awaitDltCopies(productId.toString());
    assertThat(copies).hasSize(1);
    var deadLetter = json.readTree(copies.getFirst().value());
    assertThat(deadLetter.path("eventId").asText()).isEqualTo(eventId.toString());
    assertThat(deadLetter.path("type").asText()).isEqualTo("OrderPlaced");
    assertThat(deadLetter.path("payload").path("lines").get(0).path("productId").asText())
        .isEqualTo(productId.toString());

    awaitReserved(sentinelProduct, 1);
    verify(spiedProductSalesView, times(4))
        .recordReservation(eq(productId), anyInt(), any(), any());
    assertThat(mongo.findById(productId, ProductSalesDocument.class)).isNull();
  }

  @Test
  @DisplayName("DLT de ventas indisponible conserva el evento y bloquea el avance")
  void should_keep_sales_event_pending_when_dlt_is_unavailable() throws Exception {
    UUID productId = UUID.randomUUID();
    UUID sentinelProduct = UUID.randomUUID();
    byte[] event = orderPlaced(UUID.randomUUID(), productId, 2);
    stubUnexpectedFailure(productId);
    setDltMaxMessageBytes("1");
    try {
      sendToPartition0(event, productId.toString());
      awaitAttemptsFor(productId);
      sendToPartition0(
          orderPlaced(UUID.randomUUID(), sentinelProduct, 1), sentinelProduct.toString());

      assertThat(awaitDlt(productId.toString(), Duration.ofSeconds(2))).isEmpty();
      assertNoView(productId);
      assertNoView(sentinelProduct);
    } finally {
      setDltMaxMessageBytes("1048588");
    }

    assertThat(awaitDlt(productId.toString(), Duration.ofSeconds(30))).isPresent();
    awaitReserved(sentinelProduct, 1);
    assertNoView(productId);
  }

  private void stubUnexpectedFailure(UUID productId) {
    doAnswer(
            invocation -> {
              if (productId.equals(invocation.getArgument(0))) {
                throw new IllegalStateException("unexpected sales failure");
              }
              return invocation.callRealMethod();
            })
        .when(spiedProductSalesView)
        .recordReservation(any(), anyInt(), any(), any());
  }

  private void awaitAttemptsFor(UUID productId) {
    Awaitility.await()
        .atMost(Duration.ofSeconds(60))
        .untilAsserted(
            () ->
                verify(spiedProductSalesView, atLeast(4))
                    .recordReservation(eq(productId), anyInt(), any(), any()));
  }

  private void setDltMaxMessageBytes(String value) throws Exception {
    try (Admin admin = Admin.create(kafkaAdmin.getConfigurationProperties())) {
      ConfigResource resource = new ConfigResource(ConfigResource.Type.TOPIC, DLT);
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

  private void stubStorageFailure(AtomicBoolean storageDown) {
    doAnswer(
            invocation -> {
              if (storageDown.get()) {
                throw new DataAccessResourceFailureException("transient storage failure");
              }
              return invocation.callRealMethod();
            })
        .when(spiedProductSalesView)
        .recordReservation(any(), anyInt(), any(), any());
  }

  private void awaitAttempts() {
    Awaitility.await()
        .atMost(Duration.ofSeconds(60))
        .untilAsserted(
            () ->
                verify(spiedProductSalesView, atLeast(4))
                    .recordReservation(any(), anyInt(), any(), any()));
  }

  private void sendToPartition0(byte[] value, String key) throws Exception {
    try (KafkaProducer<String, byte[]> producer = producer()) {
      send(producer, 0, key, value);
    }
  }

  private void awaitReserved(UUID productId, long reserved) {
    Awaitility.await()
        .atMost(Duration.ofSeconds(60))
        .untilAsserted(() -> assertThat(document(productId).reserved()).isEqualTo(reserved));
  }

  private void assertNoView(UUID productId) {
    assertThat(mongo.findById(productId, ProductSalesDocument.class)).isNull();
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

  private byte[] orderPlaced(UUID eventId, UUID productId, int quantity) {
    return orderPlaced(eventId, productId, quantity, 1);
  }

  private byte[] orderPlaced(UUID eventId, UUID productId, int quantity, int version) {
    return envelope(eventId, "OrderPlaced", version, placedPayload(productId, quantity));
  }

  private byte[] unknownType(UUID eventId, UUID productId) {
    return envelope(eventId, "OrderImported", 1, linesPayload(productId, 1));
  }

  private byte[] cancelled(UUID eventId, UUID productId, String fromStatus) {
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
