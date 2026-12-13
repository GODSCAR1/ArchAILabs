package com.codeja.master_acdc.ordering;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;

import java.time.Duration;
import java.util.List;
import java.util.UUID;
import org.awaitility.Awaitility;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.http.MediaType;

class CheckoutDistributedTraceIT extends CheckoutPaymentsSupport {
  private static final String TRACE_ID = "aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa";
  private static final String TRACEPARENT = "00-" + TRACE_ID + "-0123456789abcdef-01";

  @Test
  @DisplayName("Compra completa conserva una sola traza")
  void should_keep_one_trace_when_full_purchase_completes() throws Exception {
    openParticipant();

    var response =
        mvc.perform(
                post("/api/orders")
                    .contentType(MediaType.APPLICATION_JSON)
                    .content(body(1))
                    .header("Authorization", "Bearer " + bearer)
                    .header("traceparent", TRACEPARENT))
            .andReturn();

    assertThat(response.getResponse().getStatus()).isEqualTo(202);
    assertThat(response.getResponse().getHeader("Location")).isNotBlank();
    assertThat(response.getResponse().getHeader("ETag")).isEqualTo("\"1\"");
    UUID order = orderId(response.getResponse().getHeader("Location"));
    Awaitility.await()
        .atMost(Duration.ofSeconds(90))
        .pollInterval(Duration.ofMillis(500))
        .untilAsserted(
            () -> {
              settleCheckout();
              assertThat(sagaState(order)).isEqualTo("COMPLETED");
            });

    awaitPaymentStatus(order, "CAPTURED");

    assertThat(orderStatus(order)).isEqualTo("PAID");
    assertThat(available(product)).isEqualTo(9);
    assertThat(invoices(order)).isEqualTo(1);
    assertTraceParents(order);
  }

  private void assertTraceParents(UUID saga) {
    String prefix = "00-" + TRACE_ID + "-";
    assertThat(traceparents("checkout_command_outbox", saga))
        .isNotEmpty()
        .allMatch(value -> value.startsWith(prefix));
    assertThat(traceparents("inventory_checkout_outbox", saga))
        .isNotEmpty()
        .allMatch(value -> value.startsWith(prefix));
    assertThat(traceparents("billing_checkout_outbox", saga))
        .isNotEmpty()
        .allMatch(value -> value.startsWith(prefix));
    assertThat(traceparents("outbox_event", saga))
        .isNotEmpty()
        .allMatch(value -> value.startsWith(prefix));
  }

  private List<String> traceparents(String table, UUID saga) {
    return switch (table) {
      case "checkout_command_outbox" ->
          jdbc.queryForList(
              "select traceparent from checkout_command_outbox where saga_id = ?",
              String.class,
              saga);
      case "inventory_checkout_outbox" ->
          jdbc.queryForList(
              "select traceparent from inventory_checkout_outbox where saga_id = ?",
              String.class,
              saga);
      case "billing_checkout_outbox" ->
          jdbc.queryForList(
              "select traceparent from billing_checkout_outbox where saga_id = ?",
              String.class,
              saga);
      default ->
          jdbc.queryForList(
              "select traceparent from outbox_event where aggregate_id = ?", String.class, saga);
    };
  }

  private long invoices(UUID saga) {
    return jdbc.queryForObject(
        "select count(*) from billing_invoice where saga_id = ?", Long.class, saga);
  }

  private UUID orderId(String location) {
    return UUID.fromString(location.substring(location.lastIndexOf('/') + 1));
  }
}
