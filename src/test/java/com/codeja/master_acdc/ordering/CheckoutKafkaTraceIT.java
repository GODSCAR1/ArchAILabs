package com.codeja.master_acdc.ordering;

import static org.assertj.core.api.Assertions.assertThat;

import com.codeja.master_acdc.ordering.domain.model.Order;
import com.codeja.master_acdc.ordering.domain.model.OrderLine;
import java.time.Duration;
import java.util.List;
import java.util.UUID;
import org.awaitility.Awaitility;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

class CheckoutKafkaTraceIT extends CheckoutSupport {
  private static final String TRACE_ID = "aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa";
  private static final String TRACEPARENT = "00-" + TRACE_ID + "-0123456789abcdef-01";

  @Test
  @DisplayName("Contexto y mensaje se confirman juntos")
  void should_store_recovered_parent_when_inventory_command_is_consumed() {
    UUID saga = UUID.randomUUID();
    UUID product = UUID.randomUUID();
    stock(product, 10);
    kafkaClient()
        .send(
            CheckoutKafka.INVENTORY_COMMANDS,
            saga.toString(),
            """
            {"eventId":"%s","type":"ReserveStock","version":1,"occurredAt":"2026-12-05T10:15:30Z",
             "sagaId":"%s","orderId":"%s","payload":{"lines":[{"productId":"%s","quantity":1}]}}
            """
                .formatted(UUID.randomUUID(), saga, UUID.randomUUID(), product),
            TRACEPARENT);

    Awaitility.await()
        .atMost(Duration.ofSeconds(30))
        .until(
            () ->
                jdbc.queryForObject(
                        "select count(*) from inventory_checkout_outbox where saga_id = ?",
                        Long.class,
                        saga)
                    > 0);
    String stored =
        jdbc.queryForObject(
            "select traceparent from inventory_checkout_outbox where saga_id = ?",
            String.class,
            saga);
    assertThat(stored).startsWith("00-" + TRACE_ID + "-");
  }

  @Test
  @DisplayName("Contexto y mensaje se confirman juntos")
  void should_store_recovered_parent_when_billing_command_is_consumed() {
    UUID saga = UUID.randomUUID();
    kafkaClient()
        .send(
            CheckoutKafka.BILLING_COMMANDS,
            saga.toString(),
            """
            {"eventId":"%s","type":"IssueInvoice","version":1,"occurredAt":"2026-12-05T10:15:30Z",
             "sagaId":"%s","orderId":"%s","payload":{"total":10.00,"currency":"COP"}}
            """
                .formatted(UUID.randomUUID(), saga, UUID.randomUUID()),
            TRACEPARENT);

    Awaitility.await()
        .atMost(Duration.ofSeconds(30))
        .until(
            () ->
                jdbc.queryForObject(
                        "select count(*) from billing_checkout_outbox where saga_id = ?",
                        Long.class,
                        saga)
                    > 0);
    String stored =
        jdbc.queryForObject(
            "select traceparent from billing_checkout_outbox where saga_id = ?",
            String.class,
            saga);
    assertThat(stored).startsWith("00-" + TRACE_ID + "-");
  }

  @Test
  @DisplayName("Contexto y mensaje se confirman juntos")
  void should_store_recovered_parent_when_checkout_reply_is_consumed() {
    UUID saga = UUID.randomUUID();
    UUID product = UUID.randomUUID();
    stock(product, 10);
    Order order = pendingOrder(List.of(new OrderLine(product, 1)));
    start(saga, order, "10.00");

    kafkaClient().sendReply(CheckoutKafka.stockReserved(saga), saga.toString(), TRACEPARENT);

    awaitSagaState(saga, "CAPTURING_PAYMENT");
    String stored =
        jdbc.queryForObject(
            """
            select traceparent from checkout_command_outbox
            where saga_id = ? order by id desc limit 1
            """,
            String.class,
            saga);
    assertThat(stored).startsWith("00-" + TRACE_ID + "-");
  }
}
