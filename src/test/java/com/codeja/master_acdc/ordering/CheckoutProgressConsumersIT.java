package com.codeja.master_acdc.ordering;

import static org.assertj.core.api.Assertions.assertThat;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.apache.kafka.clients.consumer.ConsumerConfig;
import org.apache.kafka.clients.consumer.KafkaConsumer;
import org.apache.kafka.common.TopicPartition;
import org.apache.kafka.common.serialization.ByteArrayDeserializer;
import org.apache.kafka.common.serialization.StringDeserializer;
import org.bson.Document;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.node.ObjectNode;

class CheckoutProgressConsumersIT extends OrderProjectionTestSupport {
  @Test
  @DisplayName("Cuatro consumidores aceptan el progreso aditivo")
  void should_project_only_detail_when_progress_example_extra_fields_and_duplicate_arrive()
      throws Exception {
    try (var dlt = progressDltTail()) {
      assertCompatibleConsumers(dlt);
    }
  }

  @Test
  @DisplayName("Cuatro consumidores aceptan progreso v2 sin activar su productor")
  void should_project_only_detail_when_progress_v2_duplicates_and_v1_mix_arrive() throws Exception {
    try (var dlt = progressDltTail()) {
      assertCompatibleV2Consumers(dlt);
    }
  }

  private void assertCompatibleV2Consumers(KafkaConsumer<String, byte[]> dlt) throws Exception {
    seedOrderRows();
    byte[] v2 = Files.readAllBytes(Path.of("api/events/order-checkout-progressed.v2.example.json"));
    byte[] v1 = Files.readAllBytes(Path.of("api/events/order-checkout-progressed.v1.example.json"));
    var warning = (ObjectNode) JSON.readTree(v2);
    UUID orderId = UUID.fromString(warning.path("orderId").asText());
    publishRawOrderPlaced(0, orderId, AT);
    awaitOrderProjections();
    Before before = beforeV2();
    publishV2Sequence(orderId, v2, v1, warning);
    awaitOrderProjections();

    assertV2Unchanged(before);
    assertThat(dlt.poll(Duration.ofSeconds(2)))
        .noneMatch(record -> orderId.toString().equals(record.key()));
    assertV2Detail(orderId);
  }

  private Before beforeV2() {
    return new Before(
        mongo.findAll(Document.class, "order_summaries"),
        mongo.findAll(Document.class, "daily_sales"),
        mongo.findAll(Document.class, "daily_sales_contributions"),
        jdbc.queryForList("select * from orders order by id"),
        jdbc.queryForList("select * from stock order by product_id"));
  }

  private void publishV2Sequence(UUID orderId, byte[] v2, byte[] v1, ObjectNode warning) {
    var requested = (ObjectNode) JSON.readTree(v2);
    var requestedPayload = (ObjectNode) requested.path("payload");
    requestedPayload.put("sagaVersion", 6).put("step", "INVOICE_REQUESTED").put("retries", 0);
    publishRaw(0, orderId.toString(), requested.toString().getBytes(StandardCharsets.UTF_8));
    publishRaw(0, orderId.toString(), v2);
    publishRaw(0, orderId.toString(), v2);
    warning.put("future", true);
    ((ObjectNode) warning.path("payload")).put("future", true);
    publishRaw(0, orderId.toString(), warning.toString().getBytes(StandardCharsets.UTF_8));
    var old = (ObjectNode) JSON.readTree(v1);
    old.put("eventId", UUID.randomUUID().toString());
    old.put("orderId", orderId.toString());
    ((ObjectNode) old.path("payload"))
        .put("sagaId", warning.path("payload").path("sagaId").asText());
    publishRaw(0, orderId.toString(), old.toString().getBytes(StandardCharsets.UTF_8));
  }

  private void assertV2Unchanged(Before before) {
    assertThat(mongo.findAll(Document.class, "order_summaries")).isEqualTo(before.summaries());
    assertThat(mongo.findAll(Document.class, "daily_sales")).isEqualTo(before.days());
    assertThat(mongo.findAll(Document.class, "daily_sales_contributions"))
        .isEqualTo(before.contributions());
    assertThat(jdbc.queryForList("select * from orders order by id")).isEqualTo(before.orders());
    assertThat(jdbc.queryForList("select * from stock order by product_id"))
        .isEqualTo(before.stock());
  }

  private void assertV2Detail(UUID orderId) {
    var detail = mongo.findById(orderId, Document.class, "order_details");
    assertThat(detail.get("checkout", Document.class))
        .containsEntry("sagaVersion", 7)
        .containsEntry("stepIndex", 0)
        .containsEntry("state", "ISSUING_INVOICE")
        .containsEntry("step", "INVOICE_RETRY_WARNING")
        .containsEntry("retries", 3);
    var progress =
        detail.getList("eventHistory", Document.class).stream()
            .filter(entry -> "OrderCheckoutProgressed".equals(entry.getString("type")))
            .toList();
    assertThat(progress).hasSize(3);
    assertThat(progress)
        .extracting(entry -> entry.get("checkout", Document.class).getString("step"))
        .containsExactlyInAnyOrder(
            "INVOICE_REQUESTED", "INVOICE_RETRY_WARNING", "COMPENSATION_STUCK");
  }

  private record Before(
      List<Document> summaries,
      List<Document> days,
      List<Document> contributions,
      List<java.util.Map<String, Object>> orders,
      List<java.util.Map<String, Object>> stock) {}

  private void assertCompatibleConsumers(KafkaConsumer<String, byte[]> dlt) throws Exception {
    seedOrderRows();
    byte[] example =
        Files.readAllBytes(Path.of("api/events/order-checkout-progressed.v1.example.json"));
    var event = (ObjectNode) JSON.readTree(example);
    UUID orderId = UUID.fromString(event.path("orderId").asText());
    publishRawOrderPlaced(0, orderId, AT);
    awaitOrderProjections();
    var summariesBefore = mongo.findAll(Document.class, "order_summaries");
    var daysBefore = mongo.findAll(Document.class, "daily_sales");
    var contributionsBefore = mongo.findAll(Document.class, "daily_sales_contributions");
    var ordersBefore = jdbc.queryForList("select * from orders order by id");
    var stockBefore = jdbc.queryForList("select * from stock order by product_id");
    var before = mongo.findById(orderId, Document.class, "order_details");
    publishRaw(0, orderId.toString(), example);
    publishRaw(0, orderId.toString(), example);
    event.put("future", true);
    ((ObjectNode) event.path("payload")).put("future", true);
    publishRaw(0, orderId.toString(), event.toString().getBytes(StandardCharsets.UTF_8));
    awaitOrderProjections();
    assertOnlySupportChanged(orderId, before);
    assertThat(mongo.findAll(Document.class, "order_summaries")).isEqualTo(summariesBefore);
    assertThat(mongo.findAll(Document.class, "daily_sales")).isEqualTo(daysBefore);
    assertThat(mongo.findAll(Document.class, "daily_sales_contributions"))
        .isEqualTo(contributionsBefore);
    assertThat(jdbc.queryForList("select * from orders order by id")).isEqualTo(ordersBefore);
    assertThat(jdbc.queryForList("select * from stock order by product_id")).isEqualTo(stockBefore);
    assertThat(dlt.poll(Duration.ofSeconds(2)))
        .noneMatch(record -> orderId.toString().equals(record.key()));
  }

  private KafkaConsumer<String, byte[]> progressDltTail() {
    var consumer =
        new KafkaConsumer<String, byte[]>(
            Map.of(
                ConsumerConfig.BOOTSTRAP_SERVERS_CONFIG,
                String.join(",", kafkaConnectionDetails.getBootstrapServers()),
                ConsumerConfig.KEY_DESERIALIZER_CLASS_CONFIG,
                StringDeserializer.class,
                ConsumerConfig.VALUE_DESERIALIZER_CLASS_CONFIG,
                ByteArrayDeserializer.class));
    var partitions = List.of(new TopicPartition(ORDER_EVENTS_DLT, 0));
    consumer.assign(partitions);
    consumer.endOffsets(partitions).forEach(consumer::seek);
    return consumer;
  }

  private void assertOnlySupportChanged(UUID orderId, Document before) {
    var detail = mongo.findById(orderId, Document.class, "order_details");
    var previousFields = new Document(before);
    previousFields.remove("eventHistory");
    assertThat(detail).containsAllEntriesOf(previousFields);
    assertThat(detail.getList("eventHistory", Document.class))
        .containsAll(before.getList("eventHistory", Document.class));
    assertThat(detail.get("checkout", Document.class))
        .containsEntry("sagaVersion", 7)
        .containsEntry("stepIndex", 0)
        .containsEntry("state", "COMPENSATION_STUCK")
        .containsEntry("reason", "PAYMENT_TIMEOUT");
    List<Document> progress =
        detail.getList("eventHistory", Document.class).stream()
            .filter(entry -> "OrderCheckoutProgressed".equals(entry.getString("type")))
            .toList();
    assertThat(progress).hasSize(1);
  }
}
