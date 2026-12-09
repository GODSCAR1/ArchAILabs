package com.codeja.master_acdc.ordering;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.codeja.master_acdc.OrderBearer;
import java.util.UUID;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.JsonNode;

class CheckoutCustomerProgressIT extends CheckoutHttpSupport {
  @org.springframework.beans.factory.annotation.Autowired
  private com.codeja.master_acdc.ordering.infrastructure.adapters.out.messaging.OutboxKafkaRelay
      orderEventsRelay;

  @Test
  @DisplayName("Cliente observa procesamiento confirmación y rechazo")
  void should_expose_only_public_fields_when_customer_reads_each_state() throws Exception {
    UUID paid = accepted(2);
    awaitOrderProjections();
    assertPublicDetail(paid, "PENDING", null);
    settleCheckout();
    sendReply(CheckoutKafka.paymentCaptured(paid), paid);
    settleCheckout();
    flushOrderEvents();
    assertPublicDetail(paid, "PAID", null);

    jdbc.update("update stock set available = 10 where product_id = ?", product);
    UUID rejected = accepted(2);
    settleCheckout();
    sendReply(CheckoutKafka.paymentDeclined(rejected), rejected);
    settleCheckout();
    flushOrderEvents();
    assertPublicDetail(rejected, "REJECTED", "PAYMENT_DECLINED");
    assertThat(available(product)).isEqualTo(10);
  }

  @Test
  @DisplayName("Detalle ajeno no expone motivo ni progreso")
  void should_hide_rejection_when_another_customer_reads_the_order() throws Exception {
    UUID rejected = accepted(2);
    settleCheckout();
    sendReply(CheckoutKafka.paymentDeclined(rejected), rejected);
    settleCheckout();
    flushOrderEvents();
    String beforeStatus =
        jdbc.queryForObject("select status from orders where id = ?", String.class, rejected);
    int beforeStock = available(product);
    String foreign = OrderBearer.issue(jdbc, issuer, UUID.randomUUID(), "CUSTOMER");

    var response =
        mvc.perform(get("/api/orders/{id}", rejected).header("Authorization", "Bearer " + foreign))
            .andExpect(status().isNotFound())
            .andReturn()
            .getResponse();

    assertThat(response.getContentAsString()).doesNotContain("PAYMENT_DECLINED");
    assertThat(
            jdbc.queryForObject("select status from orders where id = ?", String.class, rejected))
        .isEqualTo(beforeStatus);
    assertThat(available(product)).isEqualTo(beforeStock);
  }

  private void flushOrderEvents() {
    for (int attempt = 0; attempt < 10; attempt++) {
      orderEventsRelay.publishPending();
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

  private void assertPublicDetail(UUID orderId, String status, String reason) throws Exception {
    var response =
        mvc.perform(get("/api/orders/{id}", orderId).header("Authorization", "Bearer " + bearer))
            .andExpect(status().isOk())
            .andReturn()
            .getResponse();
    JsonNode body = JSON.readTree(response.getContentAsString());
    assertThat(body.path("status").asText()).isEqualTo(status);
    assertThat(body.path("id").asText()).isEqualTo(orderId.toString());
    assertThat(fieldNames(body))
        .containsExactlyInAnyOrderElementsOf(
            reason == null
                ? java.util.List.of("id", "status", "lines", "catalogAvailable")
                : java.util.List.of(
                    "id", "status", "lines", "catalogAvailable", "rejectionReason"));
    if (reason != null) {
      assertThat(body.path("rejectionReason").asText()).isEqualTo(reason);
    }
  }

  private static java.util.List<String> fieldNames(JsonNode body) {
    return body.propertyNames().stream().toList();
  }
}
