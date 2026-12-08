package com.codeja.master_acdc.catalog.infrastructure.adapters.out.mongo;

import static org.assertj.core.api.Assertions.assertThat;

import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.List;
import java.util.UUID;
import org.apache.kafka.clients.admin.Admin;
import org.apache.kafka.clients.consumer.KafkaConsumer;
import org.apache.kafka.common.TopicPartition;
import org.awaitility.Awaitility;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.node.ObjectNode;

class CheckoutProgressV2ConsumerIT extends OrderEventsConsumerSupport {

  @Test
  @DisplayName("Cuatro consumidores aceptan progreso v2 sin activar su productor")
  void should_leave_sales_unchanged_when_progress_v2_duplicates_and_v1_mix_arrive()
      throws Exception {
    UUID product = UUID.randomUUID();
    UUID sentinel = UUID.randomUUID();
    byte[] v2 = resource("/events/order-checkout-progressed.v2.example.json");
    var event = (ObjectNode) json.readTree(v2);
    String key = event.path("orderId").asText();
    event.put("future", true);
    ((ObjectNode) event.path("payload")).put("future", true);
    byte[] v1 = resource("/events/order-checkout-progressed.v1.example.json");
    long end;
    try (var dlt = progressDltTail();
        var producer = producer()) {
      send(producer, 0, key, orderPlaced(UUID.randomUUID(), product, 2));
      awaitReserved(product, 2);
      var before = document(product);
      send(producer, 0, key, v2);
      send(producer, 0, key, v2);
      send(producer, 0, key, event.toString().getBytes(StandardCharsets.UTF_8));
      send(producer, 0, key, v1);
      end =
          producer
                  .send(
                      new org.apache.kafka.clients.producer.ProducerRecord<>(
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

  @Test
  @DisplayName("Versiones no soportadas conservan el rechazo previo")
  void should_send_lifecycle_v2_to_dlt_when_contract_version_is_not_supported() throws Exception {
    UUID product = UUID.randomUUID();
    String key = UUID.randomUUID().toString();
    var event = (ObjectNode) json.readTree(orderPlaced(UUID.randomUUID(), product, 1));
    event.put("type", "OrderConfirmed").put("version", 2);

    try (var producer = producer()) {
      send(producer, 0, key, event.toString().getBytes(StandardCharsets.UTF_8));

      assertThat(awaitDlt(key, Duration.ofSeconds(30))).isPresent();
    }
    assertNoView(product);
  }

  private byte[] resource(String name) throws Exception {
    try (var input = getClass().getResourceAsStream(name)) {
      assertThat(input).isNotNull();
      return input.readAllBytes();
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
}
