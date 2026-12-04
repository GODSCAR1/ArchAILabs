package com.codeja.master_acdc.ordering.infrastructure.adapters.in.messaging;

import static org.assertj.core.api.Assertions.assertThat;

import com.codeja.master_acdc.ordering.OrderProjectionTestSupport;
import com.codeja.master_acdc.ordering.application.port.OrderProjectionEvent;
import com.codeja.master_acdc.ordering.infrastructure.adapters.out.readmodel.OrderReadModelIndexInitializer;
import com.codeja.master_acdc.ordering.infrastructure.adapters.out.readmodel.OrderSummaryProjector;
import java.math.BigDecimal;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.Properties;
import java.util.Set;
import java.util.UUID;
import java.util.function.Consumer;
import org.apache.kafka.clients.consumer.ConsumerConfig;
import org.apache.kafka.clients.consumer.KafkaConsumer;
import org.apache.kafka.common.TopicPartition;
import org.apache.kafka.common.serialization.ByteArrayDeserializer;
import org.apache.kafka.common.serialization.StringDeserializer;
import org.bson.Document;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.data.mongodb.core.query.Query;
import tools.jackson.databind.node.ObjectNode;

class OrderProjectionRebuildIT extends OrderProjectionTestSupport {
  private static final String DETAIL_GROUP = "order-detail-projector";
  private static final String DETAIL_PROJECTOR = "orderDetailProjectionListener";

  @Test
  @DisplayName("Reconstrucción de resúmenes en un destino v2")
  void should_rebuild_new_destination_when_original_remains_available() {
    prepareTopicHistory();
    var original = mongo.findAll(Document.class, "order_summaries");
    new OrderReadModelIndexInitializer(mongo, "order_summaries_v2", "order_details").initialize();
    replayWithNewGroup(id, new OrderSummaryProjector(mongo, "order_summaries_v2")::project);
    assertThat(mongo.findAll(Document.class, "order_summaries_v2"))
        .containsExactlyElementsOf(original);
    assertThat(mongo.findAll(Document.class, "order_summaries"))
        .containsExactlyElementsOf(original);
  }

  @Test
  @DisplayName("Reconstrucción del detalle tras vaciado y reinicio")
  void should_rebuild_detail_when_only_its_destination_and_checkpoint_are_reset() throws Exception {
    prepareTopicHistory();
    var original = mongo.findById(id, Document.class, "order_details");
    var summariesBefore = mongo.findById(id, Document.class, "order_summaries");
    stopListener(DETAIL_PROJECTOR);
    try {
      mongo.remove(new Query(), "order_details");
      resetGroup(DETAIL_GROUP);
    } finally {
      startListener(DETAIL_PROJECTOR);
    }
    awaitOrderProjections();
    assertThat(mongo.findById(id, Document.class, "order_details")).isEqualTo(original);
    assertThat(mongo.findById(id, Document.class, "order_summaries")).isEqualTo(summariesBefore);
  }

  @Test
  @DisplayName("Reprocesar el topic sin vaciar no cambia la vista")
  void should_keep_views_when_topic_is_reprocessed_without_wiping() throws Exception {
    prepareTopicHistory();
    var original = mongo.findById(id, Document.class, "order_details");
    var summariesBefore = mongo.findById(id, Document.class, "order_summaries");
    stopListener(DETAIL_PROJECTOR);
    try {
      resetGroup(DETAIL_GROUP);
    } finally {
      startListener(DETAIL_PROJECTOR);
    }
    awaitOrderProjections();
    assertThat(mongo.findById(id, Document.class, "order_details")).isEqualTo(original);
    assertThat(mongo.findById(id, Document.class, "order_summaries")).isEqualTo(summariesBefore);
  }

  @Test
  @DisplayName("Las proyecciones siguen leyendo el historial sin cambios")
  void should_rebuild_same_models_when_history_rows_are_marked_published() {
    seedPlaced();
    transition("order.payment-started.v1", 2, "PENDING", "PAYING");
    transition("order.confirmed.v1", 3, "PAYING", "PAID");
    awaitOrderProjections();
    var summariesBefore = mongo.findById(id, Document.class, "order_summaries");
    var detailsBefore = mongo.findById(id, Document.class, "order_details");
    mongo.remove(new Query(), "order_summaries");
    mongo.remove(new Query(), "order_details");
    legacyPass.run();
    assertThat(mongo.findById(id, Document.class, "order_summaries")).isEqualTo(summariesBefore);
    assertThat(mongo.findById(id, Document.class, "order_details")).isEqualTo(detailsBefore);
  }

  private void prepareTopicHistory() {
    seedOrderRows();
    publish(id, 1, "OrderPlaced", AT, placedPayload());
    publish(
        id, 2, "OrderPaymentStarted", AT.plusSeconds(2), transitionPayload("PENDING", "PAYING"));
    publish(
        id,
        3,
        "OrderConfirmed",
        AT.plusSeconds(3),
        confirmedPayload("PAYING", "PAID", new BigDecimal("25.30")));
    awaitOrderProjections();
  }

  private void replayWithNewGroup(UUID orderId, Consumer<OrderProjectionEvent> projector) {
    Properties properties = new Properties();
    properties.put(
        ConsumerConfig.BOOTSTRAP_SERVERS_CONFIG,
        String.join(",", kafkaConnectionDetails.getBootstrapServers()));
    properties.put(ConsumerConfig.GROUP_ID_CONFIG, "order-summary-rebuild-" + UUID.randomUUID());
    properties.put(ConsumerConfig.AUTO_OFFSET_RESET_CONFIG, "earliest");
    properties.put(ConsumerConfig.ENABLE_AUTO_COMMIT_CONFIG, "false");
    properties.put(ConsumerConfig.KEY_DESERIALIZER_CLASS_CONFIG, StringDeserializer.class);
    properties.put(ConsumerConfig.VALUE_DESERIALIZER_CLASS_CONFIG, ByteArrayDeserializer.class);
    try (KafkaConsumer<String, byte[]> consumer = new KafkaConsumer<>(properties)) {
      consumer.subscribe(List.of(ORDER_EVENTS_TOPIC));
      Set<TopicPartition> assignment = Set.of();
      long deadline = System.nanoTime() + Duration.ofSeconds(30).toNanos();
      while (assignment.isEmpty() && System.nanoTime() < deadline) {
        consumer.poll(Duration.ofMillis(200));
        assignment = consumer.assignment();
      }
      assertThat(assignment).isNotEmpty();
      consumer.seekToBeginning(assignment);
      var ends = consumer.endOffsets(assignment);
      while (System.nanoTime() < deadline && !atEnd(consumer, ends)) {
        consumer
            .poll(Duration.ofMillis(500))
            .forEach(
                record -> {
                  if (orderId.toString().equals(record.key())) {
                    OrderEventMessage message =
                        JSON.readValue(record.value(), OrderEventMessage.class);
                    OrderProjectionEventMapper.toEvent(message).ifPresent(projector);
                  }
                });
      }
    }
  }

  private static boolean atEnd(
      KafkaConsumer<String, byte[]> consumer, Map<TopicPartition, Long> ends) {
    return ends.entrySet().stream()
        .allMatch(entry -> consumer.position(entry.getKey()) >= entry.getValue());
  }

  private ObjectNode placedPayload() {
    ObjectNode payload =
        JSON.createObjectNode()
            .put("customerId", customer.toString())
            .put("customerName", "Ana")
            .put("placedAt", AT.toString());
    payload
        .putArray("lines")
        .addObject()
        .put("productId", product.toString())
        .put("quantity", 3)
        .put("productName", "Producto");
    return payload;
  }

  private ObjectNode transitionPayload(String from, String to) {
    return JSON.createObjectNode().put("fromStatus", from).put("toStatus", to);
  }

  private ObjectNode confirmedPayload(String from, String to, BigDecimal amount) {
    ObjectNode payload = transitionPayload(from, to).put("fixedAmount", amount);
    payload.putArray("lines").addObject().put("productId", product.toString()).put("quantity", 3);
    return payload;
  }
}
