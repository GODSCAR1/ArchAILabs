package com.codeja.master_acdc.ordering;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.argThat;
import static org.mockito.Mockito.atLeast;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.verify;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicBoolean;
import org.apache.kafka.clients.admin.Admin;
import org.apache.kafka.clients.admin.OffsetSpec;
import org.apache.kafka.common.TopicPartition;
import org.awaitility.Awaitility;
import org.bson.Document;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.dao.DataAccessResourceFailureException;
import org.springframework.data.mongodb.core.query.Criteria;
import org.springframework.data.mongodb.core.query.Query;
import tools.jackson.databind.node.ObjectNode;

class CheckoutProgressRebuildIT extends OrderProjectionTestSupport {
  private static final String DETAIL_LISTENER = "orderDetailProjectionListener";
  private static final String DETAIL_GROUP = "order-detail-projector";

  @Test
  @DisplayName("Reconstrucción conserva motivo y pasos de recuperación")
  void should_rebuild_same_detail_when_topic_and_legacy_history_are_replayed_twice()
      throws Exception {
    seedPlaced();
    awaitOrderProjections();
    publishRaw(0, id.toString(), progress(7, "COMPENSATION_STUCK"));
    publishRaw(0, id.toString(), progress(8, "RELEASING_STOCK"));
    publishRaw(0, id.toString(), progress(9, "FAILED"));
    publishRaw(0, id.toString(), rejection());
    awaitOrderProjections();
    var expected = normalized(detail());
    var summary = mongo.findById(id, Document.class, "order_summaries");
    var orders = jdbc.queryForList("select * from orders order by id");
    var stock = jdbc.queryForList("select * from stock order by product_id");
    var commands = jdbc.queryForList("select * from checkout_command_outbox order by id");
    var outbox = jdbc.queryForList("select * from outbox_event order by id");
    replay(true);
    assertThat(normalized(detail())).isEqualTo(expected);
    replay(false);
    assertThat(normalized(detail())).isEqualTo(expected);
    assertThat(detail().getList("eventHistory", Document.class)).hasSize(4);
    assertThat(detail().get("rejection", Document.class))
        .containsEntry("reason", "PAYMENT_TIMEOUT");
    assertThat(mongo.findById(id, Document.class, "order_summaries")).isEqualTo(summary);
    assertThat(jdbc.queryForList("select * from orders order by id")).isEqualTo(orders);
    assertThat(jdbc.queryForList("select * from stock order by product_id")).isEqualTo(stock);
    assertThat(jdbc.queryForList("select * from checkout_command_outbox order by id"))
        .isEqualTo(commands);
    assertThat(jdbc.queryForList("select * from outbox_event order by id")).isEqualTo(outbox);
  }

  @Test
  void should_keep_offset_pending_when_detail_fails_after_support_metadata() throws Exception {
    seedPlaced();
    awaitOrderProjections();
    publishRawOrderPlaced(0, java.util.UUID.randomUUID(), AT);
    awaitDetailOffsetCaughtUp();
    var unavailable = new AtomicBoolean(true);
    doAnswer(
            call -> {
              if (unavailable.get()) {
                throw new DataAccessResourceFailureException("test detail unavailable");
              }
              return call.callRealMethod();
            })
        .when(spiedDetailProjection)
        .project(
            argThat(
                event ->
                    event.header().orderId().equals(id)
                        && "order.rejected.v1".equals(event.header().type())));
    try {
      publishRaw(0, id.toString(), rejection());
      awaitDetailFailureProjection();
      assertThat(detail()).containsEntry("status", "PENDING").containsEntry("version", 1);
      assertThat(detail().get("rejection", Document.class))
          .containsEntry("reason", "PAYMENT_TIMEOUT")
          .containsEntry("aggregateVersion", 2);
      assertThat(detail().getList("eventHistory", Document.class)).hasSize(1);
      assertDetailOffset(false);
    } finally {
      unavailable.set(false);
    }
    awaitOrderProjections();
    assertDetailOffset(true);
    assertThat(detail()).containsEntry("status", "REJECTED").containsEntry("version", 2);
    assertThat(detail().getList("eventHistory", Document.class)).hasSize(1);
  }

  private void awaitDetailOffsetCaughtUp() {
    Awaitility.await()
        .atMost(Duration.ofSeconds(30))
        .pollInterval(Duration.ofMillis(500))
        .untilAsserted(() -> assertDetailOffset(true));
  }

  private void awaitDetailFailureProjection() {
    Awaitility.await()
        .atMost(Duration.ofSeconds(30))
        .untilAsserted(
            () ->
                verify(spiedDetailProjection, atLeast(2))
                    .project(
                        argThat(
                            event ->
                                event.header().orderId().equals(id)
                                    && "order.rejected.v1".equals(event.header().type()))));
  }

  private void replay(boolean empty) throws Exception {
    stopListener(DETAIL_LISTENER);
    try {
      if (empty) {
        mongo.remove(Query.query(Criteria.where("_id").is(id)), "order_details");
      }
      resetGroup(DETAIL_GROUP);
      legacyPass.run();
    } finally {
      startListener(DETAIL_LISTENER);
    }
    awaitOrderProjections();
  }

  private void assertDetailOffset(boolean caughtUp) throws Exception {
    var partition = new TopicPartition(ORDER_EVENTS_TOPIC, 0);
    try (Admin admin = Admin.create(kafkaAdmin.getConfigurationProperties())) {
      long end =
          admin
              .listOffsets(Map.of(partition, OffsetSpec.latest()))
              .all()
              .get()
              .get(partition)
              .offset();
      var committed =
          admin
              .listConsumerGroupOffsets(DETAIL_GROUP)
              .partitionsToOffsetAndMetadata()
              .get()
              .get(partition);
      assertThat(committed).isNotNull();
      if (caughtUp) {
        assertThat(committed.offset()).isGreaterThanOrEqualTo(end);
      } else {
        assertThat(committed.offset()).isLessThan(end);
      }
    }
  }

  private byte[] progress(int version, String state) throws Exception {
    var event =
        (ObjectNode)
            JSON.readTree(
                Files.readString(Path.of("api/events/order-checkout-progressed.v1.example.json")));
    event.put("eventId", java.util.UUID.randomUUID().toString()).put("orderId", id.toString());
    var body = (ObjectNode) event.path("payload");
    body.put("sagaVersion", version).put("state", state);
    switch (state) {
      case "RELEASING_STOCK" ->
          body.put("step", "RELEASE_STARTED")
              .put("stepIndex", 1)
              .put("retries", 0)
              .put("compensationStep", "RELEASE_STOCK")
              .put("deadline", "2026-12-07T10:16:00Z");
      case "FAILED" -> {
        body.put("step", "STOCK_RELEASED").put("retries", 0);
        body.remove("compensationStep");
      }
      case "COMPENSATION_STUCK" -> body.put("step", "COMPENSATION_STUCK");
      default -> throw new IllegalArgumentException("Unsupported fixture state");
    }
    return event.toString().getBytes(StandardCharsets.UTF_8);
  }

  private byte[] rejection() throws Exception {
    var event =
        (ObjectNode)
            JSON.readTree(Files.readString(Path.of("api/events/order-rejected.v1.example.json")));
    event.put("eventId", java.util.UUID.randomUUID().toString()).put("orderId", id.toString());
    ((ObjectNode) event.path("payload")).put("reason", "PAYMENT_TIMEOUT");
    return event.toString().getBytes(StandardCharsets.UTF_8);
  }

  private Document detail() {
    var document = mongo.findById(id, Document.class, "order_details");
    assertThat(document).isNotNull();
    return document;
  }

  private static Document normalized(Document document) {
    var result = new Document(document);
    List<Document> history = document.getList("history", Document.class);
    result.put(
        "history",
        history.stream()
            .sorted(Comparator.comparing(entry -> entry.getString("status") + entry.getDate("at")))
            .toList());
    List<Document> events = document.getList("eventHistory", Document.class);
    result.put(
        "eventHistory",
        events.stream()
            .sorted(Comparator.comparing(entry -> entry.get("eventId").toString()))
            .toList());
    return result;
  }
}
