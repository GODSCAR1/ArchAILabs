package com.codeja.master_acdc.ordering;

import static org.assertj.core.api.Assertions.assertThat;

import com.codeja.master_acdc.ordering.infrastructure.adapters.out.readmodel.OrderReadModelIndexInitializer;
import com.codeja.master_acdc.ordering.infrastructure.adapters.out.readmodel.OrderSummaryProjector;
import org.bson.Document;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.data.mongodb.core.query.Query;

class OrderProjectionRebuildIT extends OrderProjectionTestSupport {
  @Test
  @DisplayName("Reconstrucción de resúmenes en un destino v2")
  void should_rebuild_new_destination_when_original_remains_available() {
    prepareHistory();
    long horizon = checkpoint("order-summaries");
    var original = mongo.findAll(Document.class, "order_summaries");
    jdbc.update("insert into projection_checkpoint values ('order-summaries-v2', 0)");
    new OrderReadModelIndexInitializer(mongo, "order_summaries_v2", "order_details").initialize();
    var projector = new OrderSummaryProjector(mongo, "order_summaries_v2");
    process("order-summaries-v2", projector::project, 100);
    assertThat(mongo.findAll(Document.class, "order_summaries_v2"))
        .containsExactlyElementsOf(original);
    assertThat(checkpoint("order-summaries")).isEqualTo(horizon);
    assertThat(checkpoint("order-summaries-v2")).isEqualTo(horizon);
    assertThat(mongo.findAll(Document.class, "order_summaries"))
        .containsExactlyElementsOf(original);
  }

  @Test
  @DisplayName("Reconstrucción del detalle tras vaciado y reinicio")
  void should_rebuild_detail_when_only_its_destination_and_checkpoint_are_reset() {
    prepareHistory();
    long horizon = checkpoint("order-details");
    var original = mongo.findAll(Document.class, "order_details");
    projectionControl.pauseAndRun(
        () -> {
          mongo.remove(new Query(), "order_details");
          jdbc.update(
              "update projection_checkpoint set last_event_id = 0 where projection_name ="
                  + " 'order-details'");
        });
    process("order-details", details::project, 100);
    assertThat(mongo.findAll(Document.class, "order_details")).containsExactlyElementsOf(original);
    assertThat(checkpoint("order-details")).isEqualTo(horizon);
    assertThat(checkpoint("order-summaries")).isEqualTo(horizon);
  }

  @Test
  @DisplayName("Las proyecciones siguen leyendo el historial sin cambios")
  void should_rebuild_same_models_when_history_rows_are_marked_published() {
    prepareHistory();
    var summariesBefore = mongo.findAll(Document.class, "order_summaries");
    var detailsBefore = mongo.findAll(Document.class, "order_details");
    jdbc.update("update outbox_event set message = payload, published_at = now()");
    projectionControl.pauseAndRun(
        () -> {
          mongo.remove(new Query(), "order_summaries");
          mongo.remove(new Query(), "order_details");
          jdbc.update(
              """
              update projection_checkpoint set last_event_id = 0
              where projection_name in ('order-summaries', 'order-details')
              """);
        });
    process("order-summaries", summaries::project, 100);
    process("order-details", details::project, 100);
    assertThat(mongo.findAll(Document.class, "order_summaries"))
        .containsExactlyElementsOf(summariesBefore);
    assertThat(mongo.findAll(Document.class, "order_details"))
        .containsExactlyElementsOf(detailsBefore);
  }

  private void prepareHistory() {
    seedPlaced();
    transition("order.payment-started.v1", 2, "PENDING", "PAYING");
    transition("order.confirmed.v1", 3, "PAYING", "PAID");
    awaitOrderProjections();
  }
}
