package com.codeja.master_acdc.ordering.infrastructure.adapters.out.readmodel;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.spy;

import com.codeja.master_acdc.IntegrationTest;
import com.codeja.master_acdc.ordering.application.port.OrderProjectionEvent;
import com.codeja.master_acdc.ordering.application.port.ProjectOrderDetail;
import com.codeja.master_acdc.ordering.application.port.ProjectOrderSupport;
import com.codeja.master_acdc.ordering.domain.model.OrderStatus;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicInteger;
import org.bson.Document;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.dao.DataAccessResourceFailureException;
import org.springframework.data.mongodb.core.MongoTemplate;
import org.springframework.data.mongodb.core.query.Query;
import org.springframework.data.mongodb.core.query.UpdateDefinition;

class OrderSupportProjectorIT extends IntegrationTest {
  @Autowired private MongoTemplate mongo;
  @Autowired private ProjectOrderSupport projector;
  @Autowired private ProjectOrderDetail details;
  private final UUID order = UUID.randomUUID();

  @Test
  @DisplayName("Progreso desordenado completa historia sin retroceder")
  void should_keep_newest_position_when_versions_and_steps_arrive_out_of_order() {
    place();
    var snapshot = document();
    var latest = OrderSupportProjectionFixtures.progress(order, 3, 1, "RELEASING_STOCK");
    var earlierStep = OrderSupportProjectionFixtures.progress(order, 3, 0, "RELEASING_STOCK");
    var earlierVersion = OrderSupportProjectionFixtures.progress(order, 1, 0, "REFUNDING_PAYMENT");
    projector.project(latest);
    projector.project(earlierStep);
    projector.project(earlierVersion);
    var beforeDuplicate = document();
    projector.project(latest);
    assertThat(document()).isEqualTo(beforeDuplicate);
    assertThat(document().get("checkout", Document.class))
        .isEqualTo(OrderSupportMongoMapper.checkout(latest.checkout().orElseThrow()));
    assertThat(document().getList("eventHistory", Document.class))
        .hasSize(3)
        .doesNotHaveDuplicates();
    assertThat(document()).containsAllEntriesOf(snapshot);
  }

  @Test
  @DisplayName("Progreso anterior al snapshot no entrega esqueletos")
  void should_complete_snapshot_without_losing_metadata_when_creation_arrives_last() {
    var progress = OrderSupportProjectionFixtures.progress(order, 7, 0, "FAILED");
    var rejection = OrderSupportProjectionFixtures.rejection(order, 2, "PAYMENT_TIMEOUT");
    projector.project(progress);
    projector.project(rejection);
    details.project(
        new OrderProjectionEvent(
            new OrderProjectionEvent.Header(
                "order.rejected.v1", order, 2, OrderSupportProjectionFixtures.AT),
            OrderStatus.REJECTED,
            Optional.empty(),
            Optional.empty()));
    assertThat(document())
        .containsEntry("snapshotComplete", false)
        .containsEntry("status", "REJECTED")
        .containsEntry("version", 2);
    place();
    assertThat(document())
        .containsEntry("snapshotComplete", true)
        .containsEntry("status", "REJECTED")
        .containsEntry("version", 2);
    assertThat(document().get("rejection", Document.class))
        .containsEntry("reason", "PAYMENT_TIMEOUT")
        .containsEntry("aggregateVersion", 2);
    assertThat(document().get("checkout", Document.class))
        .containsEntry("sagaVersion", 7)
        .containsEntry("state", "FAILED");
    assertThat(document().getList("eventHistory", Document.class)).hasSize(2);
  }

  @Test
  void should_remove_obsolete_fields_when_new_snapshot_has_no_compensation_or_deadline() {
    projector.project(OrderSupportProjectionFixtures.progress(order, 1, 0, "REFUNDING_PAYMENT"));
    projector.project(OrderSupportProjectionFixtures.progress(order, 2, 0, "COMPENSATION_STUCK"));
    assertThat(document().get("checkout", Document.class)).doesNotContainKey("deadline");
    projector.project(OrderSupportProjectionFixtures.progress(order, 3, 0, "COMPLETED"));
    assertThat(document().get("checkout", Document.class))
        .containsEntry("state", "COMPLETED")
        .containsEntry("retries", 0)
        .doesNotContainKeys("deadline", "reason", "compensationStep");
    assertThat(document()).containsEntry("snapshotComplete", false).containsEntry("version", 0);
  }

  @Test
  void should_keep_newer_rejection_when_older_event_completes_history() {
    var latest = OrderSupportProjectionFixtures.rejection(order, 3, "PAYMENT_TIMEOUT");
    projector.project(latest);
    projector.project(OrderSupportProjectionFixtures.rejection(order, 2, "INSUFFICIENT_STOCK"));
    projector.project(latest);
    assertThat(document().get("rejection", Document.class))
        .isEqualTo(
            new Document("sagaId", OrderSupportProjectionFixtures.SAGA)
                .append("reason", "PAYMENT_TIMEOUT")
                .append("aggregateVersion", 3));
    assertThat(document().getList("eventHistory", Document.class))
        .hasSize(2)
        .doesNotHaveDuplicates();
  }

  @Test
  void should_finish_partial_write_when_storage_recovers_and_event_is_redelivered() {
    var interrupted = spy(mongo);
    var writes = new AtomicInteger();
    doAnswer(
            invocation -> {
              if (writes.incrementAndGet() == 2) {
                throw new DataAccessResourceFailureException("test interruption");
              }
              return invocation.callRealMethod();
            })
        .when(interrupted)
        .updateFirst(
            any(Query.class),
            any(UpdateDefinition.class),
            eq(OrderDetailDocument.class),
            eq("order_details"));
    var event = OrderSupportProjectionFixtures.progress(order, 7, 0, "COMPENSATION_STUCK");
    var failing = new OrderSupportProjector(interrupted, "order_details");
    assertThatThrownBy(() -> failing.project(event))
        .isInstanceOf(DataAccessResourceFailureException.class);
    assertThat(document()).containsEntry("snapshotComplete", false).doesNotContainKey("checkout");
    assertThat(document().getList("eventHistory", Document.class)).hasSize(1);
    projector.project(event);
    var complete = document();
    projector.project(event);
    assertThat(document()).isEqualTo(complete);
    assertThat(document().getList("eventHistory", Document.class)).hasSize(1);
    assertThat(document().get("checkout", Document.class)).containsEntry("sagaVersion", 7);
  }

  private void place() {
    details.project(
        new OrderProjectionEvent(
            new OrderProjectionEvent.Header(
                "order.placed.v1", order, 1, OrderSupportProjectionFixtures.AT),
            OrderStatus.PENDING,
            Optional.of(
                new OrderProjectionEvent.Snapshot(
                    UUID.randomUUID(), "Ana", OrderSupportProjectionFixtures.AT, List.of(), false)),
            Optional.empty()));
  }

  private Document document() {
    var document = mongo.findById(order, Document.class, "order_details");
    assertThat(document).isNotNull();
    return document;
  }
}
