package com.codeja.master_acdc.ordering;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.argThat;
import static org.mockito.Mockito.atLeast;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;

import com.codeja.master_acdc.ordering.application.port.OrderProjectionEvent;
import com.codeja.master_acdc.ordering.infrastructure.adapters.out.readmodel.OrderDetailProjector;
import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.Instant;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import org.apache.kafka.clients.consumer.ConsumerRecord;
import org.awaitility.Awaitility;
import org.bson.Document;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.mockito.Mockito;
import org.springframework.dao.DataAccessException;
import org.springframework.dao.DataAccessResourceFailureException;
import org.springframework.data.mongodb.core.query.Query;
import org.springframework.data.mongodb.core.query.UpdateDefinition;
import org.springframework.kafka.support.KafkaHeaders;
import tools.jackson.databind.node.ObjectNode;

class OrderProjectionRunnerIT extends OrderProjectionTestSupport {
  private static final String SUMMARY_PROJECTOR = "orderSummaryProjectionListener";

  @Test
  void should_replay_imported_snapshot_when_history_started_before_version_twelve() {
    seedPlaced();
    jdbc.update("delete from outbox_event");
    OrderReadModelFixtures.capture(jdbc, Map.of());
    awaitOrderProjections();
    assertThat(mongo.findById(id, Document.class, "order_details"))
        .containsEntry("imported", true)
        .containsEntry("placedAt", null)
        .containsEntry("snapshotComplete", true)
        .containsEntry("version", 1);
    assertThat(mongo.findById(id, Document.class, "order_summaries"))
        .containsEntry("status", "PENDING")
        .containsEntry("version", 1);
  }

  @Test
  void should_finish_partial_mongo_steps_when_storage_failure_interrupts_history_update() {
    seedOrderRows();
    var interrupted = Mockito.spy(mongo);
    var calls = new AtomicInteger();
    Mockito.doAnswer(
            call -> {
              if (calls.incrementAndGet() == 2) {
                throw new org.springframework.dao.DataAccessResourceFailureException(
                    "injected-storage-failure");
              }
              return call.callRealMethod();
            })
        .when(interrupted)
        .updateFirst(
            Mockito.any(Query.class),
            Mockito.any(UpdateDefinition.class),
            Mockito.any(Class.class),
            Mockito.eq("order_details"));
    var projector = new OrderDetailProjector(interrupted, "order_details");
    assertThatThrownBy(() -> projector.project(placedEvent(id, customer, AT)))
        .isInstanceOf(DataAccessException.class);
    assertThat(mongo.findById(id, Document.class, "order_details"))
        .containsEntry("snapshotComplete", true)
        .containsEntry("version", 0);
    details.project(placedEvent(id, customer, AT));
    var completed = mongo.findById(id, Document.class, "order_details");
    assertThat(completed).containsEntry("version", 1).containsEntry("status", "PENDING");
    assertThat(completed.getList("lines", Document.class)).hasSize(1);
    assertThat(completed.getList("history", Document.class)).hasSize(1);
  }

  @Test
  void should_replay_all_supported_types_when_history_contains_snapshots_and_transitions() {
    seedOrderRows();
    publish(id, 1, "OrderPlaced", AT, placedPayload(AT));
    publish(
        id, 2, "OrderPaymentStarted", AT.plusSeconds(2), transitionPayload("PENDING", "PAYING"));
    publish(
        id, 3, "OrderPaymentAbandoned", AT.plusSeconds(3), transitionPayload("PAYING", "PENDING"));
    publish(
        id, 4, "OrderPaymentStarted", AT.plusSeconds(4), transitionPayload("PENDING", "PAYING"));
    publish(
        id,
        5,
        "OrderConfirmed",
        AT.plusSeconds(5),
        confirmedPayload("PAYING", "PAID", new BigDecimal("25.30")));
    publish(id, 6, "OrderRefunded", AT.plusSeconds(6), transitionPayload("PAID", "REFUNDED"));
    var before = jdbc.queryForList("select * from orders");
    awaitOrderProjections();
    assertThat(mongo.findById(id, Document.class, "order_details"))
        .containsEntry("status", "REFUNDED")
        .containsEntry("version", 6);
    assertThat(
            mongo.findById(id, Document.class, "order_details").getList("history", Document.class))
        .hasSize(6);
    assertThat(jdbc.queryForList("select * from orders")).isEqualTo(before);
    assertThat(jdbc.queryForObject("select available from stock", Integer.class)).isEqualTo(7);
  }

  @Test
  @DisplayName("Fallo después de escribir permite reintento")
  void should_repeat_mongo_write_when_postgres_progress_rolls_back() {
    seedOrderRows();
    long row = publish(id, 1, "OrderPlaced", AT, placedPayload(AT));
    awaitOrderProjections();
    var before = mongo.findById(id, Document.class, "order_details");
    jdbc.update("update outbox_event set published_at = null where id = ?", row);
    awaitOrderProjections();
    assertThat(mongo.findById(id, Document.class, "order_details")).isEqualTo(before);
    assertThat(
            mongo.findById(id, Document.class, "order_details").getList("history", Document.class))
        .hasSize(1);
    assertThat(jdbc.queryForObject("select count(*) from outbox_event", Integer.class))
        .isEqualTo(1);
  }

  @Test
  @DisplayName("Payload corrupto no bloquea el siguiente evento")
  void should_skip_corrupt_payload_when_next_event_is_valid() {
    seedOrderRows();
    publishRaw(0, id.toString(), "{not valid json".getBytes(StandardCharsets.UTF_8));
    publish(id, 1, "OrderPlaced", AT, placedPayload(AT));
    awaitOrderProjections();
    assertThat(mongo.findById(id, Document.class, "order_details"))
        .containsEntry("snapshotComplete", true);
    assertThat(awaitDlt(id.toString(), Duration.ofSeconds(10))).isPresent();
    assertThat(jdbc.queryForObject("select available from stock", Integer.class)).isEqualTo(7);
  }

  @Test
  @DisplayName("Consumidores concurrentes no comparten un progreso")
  void should_skip_locked_progress_when_other_projection_can_advance() {
    seedOrderRows();
    stopListener(SUMMARY_PROJECTOR);
    try {
      publish(id, 1, "OrderPlaced", AT, placedPayload(AT));
      publishPendingEvents();
      Awaitility.await()
          .atMost(Duration.ofSeconds(30))
          .untilAsserted(
              () ->
                  assertThat(mongo.findById(id, Document.class, "order_details"))
                      .containsEntry("snapshotComplete", true));
      assertThat(mongo.findById(id, Document.class, "order_summaries")).isNull();
    } finally {
      startListener(SUMMARY_PROJECTOR);
    }
    awaitOrderProjections();
    assertThat(mongo.findById(id, Document.class, "order_summaries"))
        .containsEntry("snapshotComplete", true);
  }

  @Test
  @DisplayName("Mongo caído no manda eventos al topic de fallos y al volver se proyectan")
  void should_keep_summary_progress_when_mongo_is_unavailable() {
    AtomicBoolean storageDown = new AtomicBoolean(true);
    stubSummaryFailure(storageDown, id);
    verifyMongoDownRecovery(storageDown, "order_summaries", () -> awaitSummaryAttempts(id));
  }

  @Test
  @DisplayName("Mongo caído no manda eventos al topic de fallos y al volver se proyectan")
  void should_keep_detail_progress_when_mongo_is_unavailable() {
    AtomicBoolean storageDown = new AtomicBoolean(true);
    stubDetailFailure(storageDown, id);
    verifyMongoDownRecovery(storageDown, "order_details", () -> awaitDetailAttempts(id));
  }

  @Test
  @DisplayName("Si el topic de fallos no acepta el mensaje, el offset no avanza y se reprocesa")
  void should_rollback_progress_when_failure_record_cannot_be_stored() throws Exception {
    seedOrderRows();
    UUID sentinel = UUID.randomUUID();
    String key = id.toString();
    setDltMaxMessageBytes("1");
    try {
      publishRaw(0, key, "{not valid json".getBytes(StandardCharsets.UTF_8));
      publishRawOrderPlaced(0, sentinel, AT.plusSeconds(1));
      assertThat(awaitDlt(key, Duration.ofSeconds(2))).isEmpty();
      assertThat(complete(sentinel)).isFalse();
      assertThat(complete(id)).isFalse();
    } finally {
      setDltMaxMessageBytes("1048588");
    }
    assertThat(awaitDlt(key, Duration.ofSeconds(30))).isPresent();
    awaitComplete(sentinel, "order_summaries");
    assertThat(complete(sentinel)).isTrue();
  }

  @Test
  @DisplayName("Fallo inesperado de resumen va al DLT tras tres reintentos y continúa la partición")
  void should_send_unexpected_summary_failure_to_dlt_when_four_failures_occur() {
    assertUnexpectedProjectionGoesToDlt(
        "order-summary-projector",
        "order_summaries",
        "order_details",
        () -> stubSummaryUnexpected(id),
        () ->
            verify(spiedSummaryProjection, times(4))
                .project(argThat(event -> event.header().orderId().equals(id))));
  }

  @Test
  @DisplayName("Fallo inesperado de detalle va al DLT tras tres reintentos y continúa la partición")
  void should_send_unexpected_detail_failure_to_dlt_when_four_failures_occur() {
    assertUnexpectedProjectionGoesToDlt(
        "order-detail-projector",
        "order_details",
        "order_summaries",
        () -> stubDetailUnexpected(id),
        () ->
            verify(spiedDetailProjection, times(4))
                .project(argThat(event -> event.header().orderId().equals(id))));
  }

  private void verifyMongoDownRecovery(
      AtomicBoolean storageDown, String collection, Runnable awaitAttempts) {
    seedOrderRows();
    UUID sentinel = UUID.randomUUID();
    var ordersBefore = jdbc.queryForList("select * from orders");
    int stockBefore = jdbc.queryForObject("select available from stock", Integer.class);
    try {
      publishRawOrderPlaced(0, id, AT);
      awaitAttempts.run();
      publishRawOrderPlaced(0, sentinel, AT.plusSeconds(1));

      assertThat(awaitDlt(id.toString(), Duration.ofSeconds(2))).isEmpty();
      if ("order_details".equals(collection)) {
        var skeleton = mongo.findById(id, Document.class, collection);
        assertThat(skeleton).isNotNull().containsEntry("snapshotComplete", false);
        assertThat(skeleton.getList("eventHistory", Document.class)).hasSize(1);
      } else {
        assertThat(mongo.findById(id, Document.class, collection)).isNull();
      }
      assertThat(mongo.findById(sentinel, Document.class, collection)).isNull();
      assertThat(jdbc.queryForList("select * from orders")).isEqualTo(ordersBefore);
      assertThat(jdbc.queryForObject("select available from stock", Integer.class))
          .isEqualTo(stockBefore);

      storageDown.set(false);
      awaitComplete(id, collection);
      awaitComplete(sentinel, collection);
      assertThat(awaitDlt(id.toString(), Duration.ofSeconds(2))).isEmpty();
    } finally {
      storageDown.set(false);
    }
  }

  private void assertUnexpectedProjectionGoesToDlt(
      String group,
      String failingCollection,
      String otherCollection,
      Runnable stub,
      Runnable verifyAttempts) {
    seedOrderRows();
    UUID sentinel = UUID.randomUUID();
    stub.run();
    var ordersBefore = jdbc.queryForList("select * from orders");
    int stockBefore = jdbc.queryForObject("select available from stock", Integer.class);

    publishRawOrderPlaced(0, id, AT);
    publishRawOrderPlaced(0, sentinel, AT.plusSeconds(1));

    Optional<ConsumerRecord<String, byte[]>> copy = awaitDlt(id.toString(), Duration.ofSeconds(30));
    assertThat(copy).isPresent();
    assertThat(originalGroup(copy.get())).isEqualTo(group);
    assertThat(awaitDlt(sentinel.toString(), Duration.ofSeconds(2))).isEmpty();

    awaitComplete(sentinel, failingCollection);
    if ("order_details".equals(failingCollection)) {
      var skeleton = mongo.findById(id, Document.class, failingCollection);
      assertThat(skeleton).isNotNull().containsEntry("snapshotComplete", false);
      assertThat(skeleton.getList("eventHistory", Document.class)).hasSize(1);
    } else {
      assertThat(mongo.findById(id, Document.class, failingCollection)).isNull();
    }
    awaitComplete(id, otherCollection);
    awaitComplete(sentinel, otherCollection);
    assertThat(jdbc.queryForList("select * from orders")).isEqualTo(ordersBefore);
    assertThat(jdbc.queryForObject("select available from stock", Integer.class))
        .isEqualTo(stockBefore);
    verifyAttempts.run();
  }

  private void stubSummaryFailure(AtomicBoolean storageDown, UUID orderId) {
    doAnswer(
            invocation -> {
              OrderProjectionEvent event = invocation.getArgument(0);
              if (storageDown.get() && event.header().orderId().equals(orderId)) {
                throw new DataAccessResourceFailureException("mongo down");
              }
              return invocation.callRealMethod();
            })
        .when(spiedSummaryProjection)
        .project(any());
  }

  private void stubDetailFailure(AtomicBoolean storageDown, UUID orderId) {
    doAnswer(
            invocation -> {
              OrderProjectionEvent event = invocation.getArgument(0);
              if (storageDown.get() && event.header().orderId().equals(orderId)) {
                throw new DataAccessResourceFailureException("mongo down");
              }
              return invocation.callRealMethod();
            })
        .when(spiedDetailProjection)
        .project(any());
  }

  private void stubSummaryUnexpected(UUID orderId) {
    doAnswer(
            invocation -> {
              OrderProjectionEvent event = invocation.getArgument(0);
              if (event.header().orderId().equals(orderId)) {
                throw new IllegalStateException("unexpected summary failure");
              }
              return invocation.callRealMethod();
            })
        .when(spiedSummaryProjection)
        .project(any());
  }

  private void stubDetailUnexpected(UUID orderId) {
    doAnswer(
            invocation -> {
              OrderProjectionEvent event = invocation.getArgument(0);
              if (event.header().orderId().equals(orderId)) {
                throw new IllegalStateException("unexpected detail failure");
              }
              return invocation.callRealMethod();
            })
        .when(spiedDetailProjection)
        .project(any());
  }

  private void awaitSummaryAttempts(UUID orderId) {
    Awaitility.await()
        .atMost(Duration.ofSeconds(60))
        .untilAsserted(
            () ->
                verify(spiedSummaryProjection, atLeast(4))
                    .project(argThat(event -> event.header().orderId().equals(orderId))));
  }

  private void awaitDetailAttempts(UUID orderId) {
    Awaitility.await()
        .atMost(Duration.ofSeconds(60))
        .untilAsserted(
            () ->
                verify(spiedDetailProjection, atLeast(4))
                    .project(argThat(event -> event.header().orderId().equals(orderId))));
  }

  private void awaitComplete(UUID orderId, String collection) {
    Awaitility.await()
        .atMost(Duration.ofSeconds(30))
        .until(
            () -> {
              Document document = mongo.findById(orderId, Document.class, collection);
              return document != null
                  && Boolean.TRUE.equals(document.getBoolean("snapshotComplete"));
            });
  }

  private static String originalGroup(ConsumerRecord<String, byte[]> copy) {
    return new String(
        copy.headers().lastHeader(KafkaHeaders.DLT_ORIGINAL_CONSUMER_GROUP).value(),
        StandardCharsets.UTF_8);
  }

  private boolean complete(UUID orderId) {
    Document document = mongo.findById(orderId, Document.class, "order_summaries");
    return document != null && Boolean.TRUE.equals(document.getBoolean("snapshotComplete"));
  }

  private ObjectNode placedPayload(Instant occurredAt) {
    ObjectNode payload =
        JSON.createObjectNode()
            .put("customerId", customer.toString())
            .put("customerName", "Ana")
            .put("placedAt", occurredAt.toString());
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
