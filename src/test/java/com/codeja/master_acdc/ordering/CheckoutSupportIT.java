package com.codeja.master_acdc.ordering;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.clearInvocations;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.codeja.master_acdc.OrderBearer;
import com.codeja.master_acdc.ordering.infrastructure.adapters.out.messaging.OutboxKafkaRelay;
import java.time.Instant;
import java.util.Date;
import java.util.List;
import java.util.UUID;
import org.bson.Document;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;

class CheckoutSupportIT extends CheckoutHttpSupport {
  private static final Instant AT = Instant.parse("2026-12-07T10:15:30Z");
  @Autowired private OutboxKafkaRelay eventRelay;
  @Autowired private org.springframework.data.mongodb.core.MongoTemplate mongo;

  @Test
  @DisplayName("Soporte obtiene historial y progreso proyectados")
  void should_read_projected_view_when_support_queries_another_customers_order() throws Exception {
    UUID orderId = accepted(2);
    settleCheckout();
    sendReply(CheckoutKafka.paymentCaptured(orderId), orderId);
    settleCheckout();
    flushOrderEvents();
    String support = OrderBearer.issue(jdbc, issuer, UUID.randomUUID(), "SUPPORT");
    String admin = OrderBearer.issue(jdbc, issuer, UUID.randomUUID(), "ADMIN");
    jdbc.update("update orders set status = 'CANCELLED' where id = ?", orderId);
    clearInvocations(spiedOrders, spiedCheckoutSagas);
    wiremock().resetRequests();

    for (String token : List.of(support, admin)) {
      mvc.perform(
              get("/api/orders/{id}/support", orderId).header("Authorization", "Bearer " + token))
          .andExpect(status().isOk())
          .andExpect(jsonPath("$.id").value(orderId.toString()))
          .andExpect(jsonPath("$.status").value("PAID"))
          .andExpect(jsonPath("$.saga.state").value("COMPLETED"))
          .andExpect(jsonPath("$.history[0].type").value("OrderPlaced"));
    }

    verifyNoInteractions(spiedOrders, spiedCheckoutSagas);
    assertThat(wiremock().findAllUnmatchedRequests()).isEmpty();
  }

  @Test
  @DisplayName("Consulta distingue ausencia y detalle incompleto")
  void should_distinguish_absence_from_pending_projection_when_view_is_not_ready()
      throws Exception {
    String support = OrderBearer.issue(jdbc, issuer, UUID.randomUUID(), "SUPPORT");
    mvc.perform(
            get("/api/orders/{id}/support", UUID.randomUUID())
                .header("Authorization", "Bearer " + support))
        .andExpect(status().isNotFound())
        .andExpect(
            jsonPath("$.type").value("https://api.master-acdc.dev/problems/order-not-found"));
    mvc.perform(
            get("/api/orders/{id}/support", "not-a-uuid")
                .header("Authorization", "Bearer " + support))
        .andExpect(status().isNotFound());

    UUID skeleton = UUID.randomUUID();
    mongo.insert(
        new Document("_id", skeleton)
            .append("status", "PENDING")
            .append("version", 0)
            .append("snapshotComplete", false),
        "order_details");
    mvc.perform(
            get("/api/orders/{id}/support", skeleton).header("Authorization", "Bearer " + support))
        .andExpect(status().isServiceUnavailable())
        .andExpect(header().string("Retry-After", "1"))
        .andExpect(
            jsonPath("$.type")
                .value("https://api.master-acdc.dev/problems/order-projection-pending"));
  }

  @Test
  @DisplayName("Pedido anterior no inventa pasos de compra")
  void should_return_legacy_history_without_saga_when_order_precedes_progress() throws Exception {
    UUID id = UUID.randomUUID();
    mongo.insert(
        new Document("_id", id)
            .append("status", "PENDING")
            .append("version", 1)
            .append("snapshotComplete", true)
            .append(
                "history", List.of(new Document("status", "PENDING").append("at", Date.from(AT)))),
        "order_details");
    String support = OrderBearer.issue(jdbc, issuer, UUID.randomUUID(), "SUPPORT");

    mvc.perform(get("/api/orders/{id}/support", id).header("Authorization", "Bearer " + support))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.saga").doesNotExist())
        .andExpect(jsonPath("$.history[0].legacy").value(true))
        .andExpect(jsonPath("$.history[0].status").value("PENDING"))
        .andExpect(jsonPath("$.history[0].eventId").doesNotExist())
        .andExpect(jsonPath("$.history[0].type").doesNotExist());
  }

  private void flushOrderEvents() {
    for (int attempt = 0; attempt < 10; attempt++) {
      eventRelay.publishPending();
      awaitOrderProjections();
      Integer pending =
          jdbc.queryForObject(
              """
              select count(*) from outbox_event
              where message is not null and published_at is null
              """,
              Integer.class);
      if (pending == 0) {
        return;
      }
    }
  }
}
