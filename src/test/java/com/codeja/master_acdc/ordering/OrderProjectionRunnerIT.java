package com.codeja.master_acdc.ordering;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.codeja.master_acdc.ordering.infrastructure.adapters.out.readmodel.OrderSummaryProjector;
import com.mongodb.client.MongoClients;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import org.bson.Document;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.dao.DataAccessException;
import org.springframework.data.mongodb.core.MongoTemplate;
import org.springframework.transaction.support.TransactionTemplate;

class OrderProjectionRunnerIT extends OrderProjectionTestSupport {
  @Test
  void should_replay_imported_snapshot_when_history_started_before_version_twelve() {
    seedPlaced();
    jdbc.update("delete from outbox_event");
    OrderReadModelFixtures.capture(jdbc, java.util.Map.of());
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
  void should_register_sanitized_failure_when_payload_metadata_disagrees_with_envelope() {
    var payload =
        JSON.createObjectNode()
            .put("type", "order.confirmed.v1")
            .put("orderId", java.util.UUID.randomUUID().toString())
            .put("aggregateVersion", 3)
            .put("occurredAt", AT.plusSeconds(3).toString())
            .put("fromStatus", "PAYING")
            .put("toStatus", "PAID");
    append("order.confirmed.v1", 3, JSON.writeValueAsString(payload));
    process("order-summaries", summaries::project, 100);
    assertThat(checkpoint("order-summaries")).isEqualTo(1);
    assertThat(jdbc.queryForObject("select error from projection_failure", String.class))
        .isEqualTo("invalid-event-payload");
    assertThat(
            jdbc.queryForObject(
                    "select failed_at from projection_failure", java.sql.Timestamp.class)
                .toInstant())
        .isEqualTo(AT);
  }

  @Test
  void should_finish_partial_mongo_steps_when_storage_failure_interrupts_history_update() {
    seedPlaced();
    var interrupted = org.mockito.Mockito.spy(mongo);
    var calls = new java.util.concurrent.atomic.AtomicInteger();
    org.mockito.Mockito.doAnswer(
            call -> {
              if (calls.incrementAndGet() == 2) {
                throw new org.springframework.dao.DataAccessResourceFailureException(
                    "injected-storage-failure");
              }
              return call.callRealMethod();
            })
        .when(interrupted)
        .updateFirst(
            org.mockito.ArgumentMatchers.any(
                org.springframework.data.mongodb.core.query.Query.class),
            org.mockito.ArgumentMatchers.any(
                org.springframework.data.mongodb.core.query.UpdateDefinition.class),
            org.mockito.ArgumentMatchers.any(Class.class),
            org.mockito.ArgumentMatchers.eq("order_details"));
    var projector =
        new com.codeja.master_acdc.ordering.infrastructure.adapters.out.readmodel
            .OrderDetailProjector(interrupted, "order_details");
    assertThatThrownBy(() -> process("order-details", projector::project, 100))
        .isInstanceOf(DataAccessException.class);
    assertThat(checkpoint("order-details")).isZero();
    assertThat(mongo.findById(id, Document.class, "order_details"))
        .containsEntry("snapshotComplete", true)
        .containsEntry("version", 0);
    process("order-details", details::project, 100);
    var completed = mongo.findById(id, Document.class, "order_details");
    assertThat(completed).containsEntry("version", 1).containsEntry("status", "PENDING");
    assertThat(completed.getList("lines", Document.class)).hasSize(1);
    assertThat(completed.getList("history", Document.class)).hasSize(1);
  }

  @Test
  void should_replay_all_supported_types_when_history_contains_snapshots_and_transitions() {
    seedPlaced();
    transition("order.payment-started.v1", 2, "PENDING", "PAYING");
    transition("order.payment-abandoned.v1", 3, "PAYING", "PENDING");
    transition("order.payment-started.v1", 4, "PENDING", "PAYING");
    transition("order.confirmed.v1", 5, "PAYING", "PAID");
    transition("order.refunded.v1", 6, "PAID", "REFUNDED");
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
  @DisplayName("Payload corrupto no bloquea el siguiente evento")
  void should_skip_corrupt_payload_when_next_event_is_valid() {
    append("order.confirmed.v1", 1, "{\"private\":\"pii-marker@example.com\"}");
    long unknown = append("order.unknown.v1", 2, "{}");
    seedPlaced();
    long horizon = transition("order.cancelled.v1", 2, "PENDING", "CANCELLED");
    awaitOrderProjections();
    assertThat(checkpoint("order-summaries")).isEqualTo(horizon);
    assertThat(mongo.findById(id, Document.class, "order_details"))
        .containsEntry("status", "CANCELLED")
        .containsEntry("snapshotComplete", true);
    assertThat(jdbc.queryForList("select error from projection_failure", String.class))
        .hasSize(4)
        .containsOnly("invalid-event-payload");
    assertThat(
            jdbc.queryForObject(
                "select count(*) from projection_failure where event_id = ?",
                Integer.class,
                unknown))
        .isEqualTo(2);
    assertThat(jdbc.queryForObject("select available from stock", Integer.class)).isEqualTo(7);
  }

  @Test
  void should_stop_at_first_recent_event_when_later_id_is_already_eligible() {
    seedPlaced();
    jdbc.update("update outbox_event set created_at = now()");
    transition("order.payment-started.v1", 2, "PENDING", "PAYING");
    process("order-summaries", summaries::project, 100);
    assertThat(checkpoint("order-summaries")).isZero();
    assertThat(mongo.getCollection("order_summaries").countDocuments()).isZero();
    jdbc.update("update outbox_event set created_at = now() - interval '3 seconds'");
    process("order-summaries", summaries::project, 1);
    assertThat(checkpoint("order-summaries")).isEqualTo(1);
    assertThat(mongo.findById(id, Document.class, "order_summaries")).containsEntry("version", 1);
    process("order-summaries", summaries::project, 1);
    assertThat(checkpoint("order-summaries")).isEqualTo(2);
  }

  @Test
  @DisplayName("Fallo después de escribir permite reintento")
  void should_repeat_mongo_write_when_postgres_progress_rolls_back() {
    seedPlaced();
    assertThatThrownBy(
            () ->
                process(
                    "order-details",
                    event -> {
                      details.project(event);
                      throw new IllegalStateException("simulated-progress-failure");
                    },
                    100))
        .isInstanceOf(IllegalStateException.class);
    assertThat(checkpoint("order-details")).isZero();
    var before = mongo.findById(id, Document.class, "order_details");
    process("order-details", details::project, 100);
    assertThat(mongo.findById(id, Document.class, "order_details")).isEqualTo(before);
    assertThat(checkpoint("order-details")).isEqualTo(1);
    assertThat(jdbc.queryForObject("select count(*) from outbox_event", Integer.class))
        .isEqualTo(1);
  }

  @Test
  void should_keep_progress_when_mongo_is_unavailable() {
    seedPlaced();
    try (var unavailable =
        MongoClients.create(
            "mongodb://127.0.0.1:1/?serverSelectionTimeoutMS=100&connectTimeoutMS=100")) {
      var projector =
          new OrderSummaryProjector(new MongoTemplate(unavailable, "ordering"), "order_summaries");
      assertThatThrownBy(() -> process("order-summaries", projector::project, 100))
          .isInstanceOf(DataAccessException.class);
    }
    assertThat(checkpoint("order-summaries")).isZero();
    assertThat(jdbc.queryForObject("select count(*) from projection_failure", Integer.class))
        .isZero();
  }

  @Test
  void should_rollback_progress_when_failure_record_cannot_be_stored() {
    append("order.placed.v1", 1, "{}");
    jdbc.execute(
        "alter table projection_failure add constraint reject_failure check (false) not valid");
    try {
      assertThatThrownBy(() -> process("order-summaries", summaries::project, 100))
          .isInstanceOf(DataAccessException.class);
      assertThat(checkpoint("order-summaries")).isZero();
    } finally {
      jdbc.execute("alter table projection_failure drop constraint reject_failure");
    }
    process("order-summaries", summaries::project, 100);
    assertThat(checkpoint("order-summaries")).isEqualTo(1);
  }

  @Test
  @DisplayName("Consumidores concurrentes no comparten un progreso")
  void should_skip_locked_progress_when_other_projection_can_advance() {
    seedPlaced();
    try (var executor = Executors.newFixedThreadPool(2)) {
      new TransactionTemplate(manager)
          .executeWithoutResult(
              status -> {
                jdbc.queryForList(
                    """
                    select last_event_id from projection_checkpoint
                    where projection_name = 'order-summaries' for update
                    """);
                var same =
                    executor.submit(() -> process("order-summaries", summaries::project, 100));
                var other = executor.submit(() -> process("order-details", details::project, 100));
                org.assertj.core.api.Assertions.assertThatCode(
                        () -> {
                          same.get(5, TimeUnit.SECONDS);
                          other.get(5, TimeUnit.SECONDS);
                        })
                    .doesNotThrowAnyException();
                assertThat(checkpoint("order-summaries")).isZero();
                assertThat(checkpoint("order-details")).isEqualTo(1);
              });
    }
  }
}
