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

import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicBoolean;
import org.apache.kafka.clients.admin.Admin;
import org.apache.kafka.clients.admin.AlterConfigOp;
import org.apache.kafka.clients.admin.ConfigEntry;
import org.apache.kafka.clients.consumer.ConsumerRecord;
import org.apache.kafka.clients.consumer.KafkaConsumer;
import org.apache.kafka.clients.producer.KafkaProducer;
import org.apache.kafka.clients.producer.ProducerRecord;
import org.apache.kafka.common.TopicPartition;
import org.apache.kafka.common.config.ConfigResource;
import org.awaitility.Awaitility;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.dao.DataAccessResourceFailureException;
import tools.jackson.databind.node.ObjectNode;

class OrderEventsConsumerIT extends OrderEventsConsumerSupport {

  @Test
  @DisplayName("Cuatro consumidores aceptan el progreso aditivo")
  void should_leave_sales_unchanged_when_progress_example_extra_fields_and_duplicate_arrive()
      throws Exception {
    UUID product = UUID.randomUUID();
    UUID sentinel = UUID.randomUUID();
    byte[] example;
    try (var input =
        getClass().getResourceAsStream("/events/order-checkout-progressed.v1.example.json")) {
      assertThat(input).isNotNull();
      example = input.readAllBytes();
    }
    var event = (ObjectNode) json.readTree(example);
    String key = event.path("orderId").asText();
    long end;
    try (var dlt = progressDltTail();
        var producer = producer()) {
      send(producer, 0, key, orderPlaced(UUID.randomUUID(), product, 2));
      awaitReserved(product, 2);
      var before = document(product);
      send(producer, 0, key, example);
      send(producer, 0, key, example);
      event.put("future", true);
      ((ObjectNode) event.path("payload")).put("future", true);
      send(producer, 0, key, event.toString().getBytes(StandardCharsets.UTF_8));
      end =
          producer
                  .send(
                      new ProducerRecord<>(
                          TOPIC, 0, key, orderPlaced(UUID.randomUUID(), sentinel, 1)))
                  .get()
                  .offset()
              + 1;
      awaitReserved(sentinel, 1);
      awaitCommittedProgress(end);
      assertThat(document(product)).isEqualTo(before);
      assertThat(mongo.findAll(ProductSalesDocument.class)).hasSize(2);
      assertThat(dlt.poll(Duration.ofSeconds(2))).noneMatch(record -> key.equals(record.key()));
    }
  }

  private KafkaConsumer<String, byte[]> progressDltTail() {
    var consumer = dltConsumer();
    var partitions = List.of(new TopicPartition(DLT, 0));
    consumer.assign(partitions);
    consumer.endOffsets(partitions).forEach(consumer::seek);
    return consumer;
  }

  private void awaitCommittedProgress(long end) throws Exception {
    try (Admin admin = Admin.create(kafkaAdmin.getConfigurationProperties())) {
      Awaitility.await()
          .atMost(Duration.ofSeconds(30))
          .untilAsserted(
              () -> {
                var offsets =
                    admin
                        .listConsumerGroupOffsets("catalog-service")
                        .partitionsToOffsetAndMetadata()
                        .get();
                var committed = offsets.get(new TopicPartition(TOPIC, 0));
                assertThat(committed).isNotNull();
                assertThat(committed.offset()).isGreaterThanOrEqualTo(end);
              });
    }
  }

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
}
