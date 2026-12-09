package com.codeja.master_acdc.ordering;

import static com.github.tomakehurst.wiremock.client.WireMock.containing;
import static com.github.tomakehurst.wiremock.client.WireMock.get;
import static com.github.tomakehurst.wiremock.client.WireMock.okJson;
import static com.github.tomakehurst.wiremock.client.WireMock.urlPathEqualTo;
import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.codeja.master_acdc.OrderBearer;
import com.codeja.master_acdc.ordering.CheckoutWorkload.Scenario;
import java.math.BigDecimal;
import java.time.Duration;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.apache.kafka.clients.admin.Admin;
import org.apache.kafka.clients.admin.OffsetSpec;
import org.apache.kafka.clients.consumer.OffsetAndMetadata;
import org.apache.kafka.common.TopicPartition;
import org.apache.kafka.common.errors.GroupIdNotFoundException;
import org.awaitility.Awaitility;
import org.springframework.http.MediaType;
import org.springframework.test.json.JsonContent;

/** Entrada HTTP estricta, participantes reales y medición de saldos de los caminos de checkout. */
abstract class CheckoutFailurePathsSupport extends CheckoutPaymentsSupport {
  static final Duration CHECKOUT = Duration.ofSeconds(90);
  private static final String INVENTORY_GROUP = "inventory-checkout";
  private static final String ORCHESTRATOR_GROUP = "checkout-orchestrator";
  private static final String BILLING_GROUP = "billing-checkout";

  record Fixture(Scenario scenario, UUID product, long price, int initialStock) {}

  record Purchase(UUID sagaId, Scenario scenario, UUID product, BigDecimal total) {}

  UUID create(UUID product) throws Exception {
    bearer = OrderBearer.issue(jdbc, issuer, customer, "CUSTOMER");
    var response =
        mvc.perform(
                post("/api/orders")
                    .header("Authorization", "Bearer " + bearer)
                    .contentType(MediaType.APPLICATION_JSON)
                    .content(body(product)))
            .andExpect(status().isAccepted())
            .andReturn()
            .getResponse();
    UUID id = UUID.fromString(JSON.readTree(response.getContentAsString()).path("id").asText());
    assertThat(response.getHeader("Location")).isEqualTo("/api/orders/" + id);
    assertThat(response.getHeader("ETag")).isEqualTo("\"1\"");
    assertThat(new JsonContent(response.getContentAsString()))
        .isStrictlyEqualTo(
            """
            {"id":"%s","status":"PENDING","lines":[{"productId":"%s","quantity":1}]}
            """
                .formatted(id, product));
    return id;
  }

  Purchase execute(Fixture fixture) throws Exception {
    UUID saga = create(fixture.product());
    BigDecimal fixed = fixedTotal(saga);
    assertThat(fixed)
        .as("importe fijado antes del fallo")
        .isEqualByComparingTo(BigDecimal.valueOf(fixture.price()));
    assertThat(currency(saga)).isEqualTo("COP");
    drive(saga, fixture);
    return new Purchase(saga, fixture.scenario(), fixture.product(), fixed);
  }

  Fixture fixture(Scenario scenario, UUID product, long price, int initialStock) {
    wiremock()
        .register(
            get(urlPathEqualTo("/internal/catalog/prices"))
                .withQueryParam("ids", containing(product.toString()))
                .atPriority(1)
                .willReturn(
                    okJson(
                        """
                        [{"id":"%s","sku":"SKU","amount":%d}]
                        """
                            .formatted(product, price))));
    stock(product, initialStock);
    return new Fixture(scenario, product, price, initialStock);
  }

  BigDecimal fixedTotal(UUID saga) {
    return jdbc.queryForObject(
        "select total from checkout_saga where id = ?", BigDecimal.class, saga);
  }

  String currency(UUID saga) {
    return jdbc.queryForObject(
        "select currency from checkout_saga where id = ?", String.class, saga);
  }

  void settle(UUID saga) {
    Awaitility.await()
        .atMost(CHECKOUT)
        .pollInterval(Duration.ofMillis(100))
        .alias("checkout de " + saga)
        .until(
            () -> {
              checkoutRelay.publishPending();
              inventoryRelay.publishPending();
              billingRelay.publishPending();
              return terminal(saga);
            });
    drain();
  }

  void drain() {
    Awaitility.await()
        .atMost(CHECKOUT)
        .pollInterval(Duration.ofMillis(250))
        .alias("outboxes y grupos del checkout")
        .until(
            () -> {
              checkoutRelay.publishPending();
              inventoryRelay.publishPending();
              billingRelay.publishPending();
              return pendingCommands() == 0
                  && pendingReplies() == 0
                  && pendingBillingReplies() == 0
                  && participant.pendingReplies() == 0
                  && lag(CheckoutKafka.INVENTORY_COMMANDS, INVENTORY_GROUP) == 0
                  && lag(CheckoutKafka.REPLIES, ORCHESTRATOR_GROUP) == 0
                  && lag(CheckoutKafka.BILLING_COMMANDS, BILLING_GROUP) == 0
                  && lag(
                          CheckoutPaymentsParticipant.COMMANDS_TOPIC,
                          CheckoutPaymentsParticipant.GROUP)
                      == 0;
            });
  }

  long lag(String topic, String group) {
    try (Admin admin = Admin.create(Map.of("bootstrap.servers", kafka.getBootstrapServers()))) {
      List<TopicPartition> partitions =
          admin
              .describeTopics(List.of(topic))
              .allTopicNames()
              .get()
              .get(topic)
              .partitions()
              .stream()
              .map(partition -> new TopicPartition(topic, partition.partition()))
              .toList();
      Map<TopicPartition, OffsetSpec> latest = new HashMap<>();
      partitions.forEach(partition -> latest.put(partition, OffsetSpec.latest()));
      var ends = admin.listOffsets(latest).all().get();
      Map<TopicPartition, OffsetAndMetadata> committed = committed(admin, group);
      long lag = 0;
      for (TopicPartition partition : partitions) {
        OffsetAndMetadata position = committed.get(partition);
        long consumed = position == null ? ends.get(partition).offset() : position.offset();
        lag += Math.max(0L, ends.get(partition).offset() - consumed);
      }
      return lag;
    } catch (InterruptedException interrupted) {
      Thread.currentThread().interrupt();
      throw new IllegalStateException("Interrumpido al leer el lag de " + group, interrupted);
    } catch (java.util.concurrent.ExecutionException failure) {
      throw new IllegalStateException("No pude leer el lag de " + group, failure);
    }
  }

  private static Map<TopicPartition, OffsetAndMetadata> committed(Admin admin, String group)
      throws java.util.concurrent.ExecutionException, InterruptedException {
    try {
      return admin.listConsumerGroupOffsets(group).partitionsToOffsetAndMetadata().get();
    } catch (java.util.concurrent.ExecutionException failure) {
      if (failure.getCause() instanceof GroupIdNotFoundException) {
        return Map.of();
      }
      throw failure;
    }
  }

  private void drive(UUID saga, Fixture fixture) {
    switch (fixture.scenario()) {
      case INVENTORY_TIMEOUT -> withholdInventoryReply(saga, fixture);
      case PAYMENT_TIMEOUT -> captureWithoutResponse(saga);
      default -> {
        // Éxito, stock insuficiente y pago rechazado se resuelven con los relays.
      }
    }
    settle(saga);
  }

  private void withholdInventoryReply(UUID saga, Fixture fixture) {
    int before = available(fixture.product());
    Awaitility.await()
        .atMost(CHECKOUT)
        .pollInterval(Duration.ofMillis(100))
        .alias("reserva real de inventario")
        .until(
            () -> {
              checkoutRelay.publishPending();
              return pendingStockReplies(saga) >= 1;
            });
    assertThat(available(fixture.product()))
        .as("reserva aplicada antes de vencer")
        .isEqualTo(before - 1);
    assertThat(sagaState(saga)).isEqualTo("RESERVING_STOCK");
    advanceToDeadline(saga);
    checkoutTimeoutJob.runOnce();
    assertThat(sagaState(saga)).isEqualTo("RELEASING_STOCK");
    assertThat(sagaReason(saga)).isEqualTo("INVENTORY_TIMEOUT");
  }

  private void captureWithoutResponse(UUID saga) {
    Awaitility.await()
        .atMost(CHECKOUT)
        .pollInterval(Duration.ofMillis(100))
        .alias("cobro real sin respuesta de " + saga)
        .until(
            () -> {
              checkoutRelay.publishPending();
              inventoryRelay.publishPending();
              return "CAPTURE_UNCERTAIN".equals(participant.paymentStatus(saga));
            });
    var captured = participant.movements(List.of(saga));
    assertThat(captured.captured(saga).amount())
        .as("CAPTURE real antes del vencimiento")
        .isEqualByComparingTo(fixedTotal(saga));
    assertThat(captured.refunded(saga).amount()).isEqualByComparingTo("0.00");
    advanceToDeadline(saga);
    checkoutTimeoutJob.runOnce();
    assertThat(sagaState(saga)).isEqualTo("REFUNDING_PAYMENT");
    assertThat(sagaReason(saga)).isEqualTo("PAYMENT_TIMEOUT");
  }

  private long pendingStockReplies(UUID saga) {
    Long pending =
        jdbc.queryForObject(
            """
            select count(*) from inventory_checkout_outbox
            where saga_id = ? and published_at is null
            """,
            Long.class,
            saga);
    return pending == null ? 0 : pending;
  }

  private boolean terminal(UUID saga) {
    return "COMPLETED".equals(sagaState(saga)) || "FAILED".equals(sagaState(saga));
  }

  private static String body(UUID product) {
    return """
    {"lines":[{"productId":"%s","quantity":1}]}
    """
        .formatted(product);
  }
}
