package com.codeja.master_acdc.ordering;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.awaitility.Awaitility.await;

import java.util.List;
import java.util.Set;
import java.util.UUID;
import org.apache.kafka.common.TopicPartition;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.kafka.config.KafkaListenerEndpointRegistry;
import org.springframework.kafka.listener.MessageListenerContainer;

class CheckoutOrchestratorRestartIT extends CheckoutHttpSupport {
  @Autowired private KafkaListenerEndpointRegistry registry;

  @Test
  @DisplayName("Reinicio de listeners completa la compra con una única solicitud de captura")
  void should_complete_without_another_capture_when_orchestrator_listeners_restart()
      throws Exception {
    UUID saga = accepted(2);
    settleCheckout();
    awaitSagaState(saga, "CAPTURING_PAYMENT");
    Capture original = capture(saga);
    assertCapture(original, saga);
    assertThat(available(product)).isEqualTo(8);

    withStoppedListeners(
        () -> {
          sendReply(CheckoutKafka.paymentCaptured(saga), saga);
          sendReply(CheckoutKafka.invoiceIssued(saga), saga);
          assertThat(sagaState(saga)).isEqualTo("CAPTURING_PAYMENT");
          assertThat(orderStatus(saga)).isEqualTo("PENDING");
          assertThat(capture(saga)).isEqualTo(original);
        });

    await()
        .atMost(checkoutTimeout())
        .untilAsserted(
            () -> {
              assertThat(sagaState(saga)).isEqualTo("COMPLETED");
              assertThat(orderStatus(saga)).isEqualTo("PAID");
            });
    settleCheckout();
    assertThat(capture(saga)).isEqualTo(original);
    assertThat(commands(CheckoutKafka.PAYMENTS_COMMANDS, saga)).isEqualTo(1);
    assertThat(commands(CheckoutKafka.INVENTORY_COMMANDS, saga)).isEqualTo(1);
    assertThat(commands(CheckoutKafka.BILLING_COMMANDS, saga)).isEqualTo(1);
    assertThat(invoiceRows(saga)).singleElement();
    assertThat(available(product)).isEqualTo(8);
    assertThat(events(saga)).containsExactly("order.placed.v1", "order.confirmed.v1");
  }

  @Test
  @DisplayName("Los listeners se recuperan aunque falle el cuerpo de la interrupción")
  void should_restart_listeners_when_interrupted_body_fails() {
    List<ListenerSnapshot> before = snapshotListeners();
    AssertionError failure = new AssertionError("fallo dirigido durante la interrupción");

    assertThatThrownBy(
            () ->
                withStoppedListeners(
                    () -> {
                      throw failure;
                    }))
        .isSameAs(failure);

    assertRestored(before);
  }

  private void withStoppedListeners(Runnable action) {
    List<ListenerSnapshot> before = snapshotListeners();
    try {
      registry.stop();
      await()
          .atMost(checkoutTimeout())
          .untilAsserted(
              () ->
                  before.forEach(
                      snapshot -> assertThat(snapshot.container().isRunning()).isFalse()));
      action.run();
    } finally {
      registry.start();
      await().atMost(checkoutTimeout()).untilAsserted(() -> assertRestored(before));
    }
  }

  private List<ListenerSnapshot> snapshotListeners() {
    var containers = List.copyOf(registry.getListenerContainers());
    assertThat(containers)
        .extracting(MessageListenerContainer::getListenerId)
        .contains("checkoutRepliesListener");
    await()
        .atMost(checkoutTimeout())
        .untilAsserted(
            () ->
                containers.forEach(
                    container -> {
                      assertThat(container.isRunning()).isTrue();
                      assertThat(container.getAssignedPartitions()).isNotEmpty();
                    }));
    return containers.stream()
        .map(
            container ->
                new ListenerSnapshot(container, Set.copyOf(container.getAssignedPartitions())))
        .toList();
  }

  private void assertRestored(List<ListenerSnapshot> snapshots) {
    snapshots.forEach(
        snapshot -> {
          assertThat(snapshot.container().isRunning())
              .as(snapshot.container().getListenerId())
              .isTrue();
          assertThat(snapshot.container().getAssignedPartitions())
              .containsExactlyInAnyOrderElementsOf(snapshot.partitions());
        });
  }

  private Capture capture(UUID saga) {
    var captures =
        jdbc.query(
            """
            select event_id, message::text, published_at is not null as published
            from checkout_command_outbox
            where saga_id = ? and message->>'type' = 'CapturePayment'
            """,
            (row, index) ->
                new Capture(
                    row.getObject("event_id", UUID.class),
                    row.getString("message"),
                    row.getBoolean("published")),
            saga);
    assertThat(captures).hasSize(1);
    return captures.getFirst();
  }

  private void assertCapture(Capture capture, UUID saga) {
    assertThat(capture.eventId()).isNotNull();
    assertThat(capture.published()).isTrue();
    var message = JSON.readTree(capture.message());
    assertThat(message.path("eventId").asText()).isEqualTo(capture.eventId().toString());
    assertThat(message.path("type").asText()).isEqualTo("CapturePayment");
    assertThat(message.path("sagaId").asText()).isEqualTo(saga.toString());
    assertThat(message.path("payload").path("total").decimalValue()).isEqualByComparingTo("200.00");
    assertThat(message.path("payload").path("currency").asText()).isEqualTo("COP");
  }

  private record Capture(UUID eventId, String message, boolean published) {}

  private record ListenerSnapshot(
      MessageListenerContainer container, Set<TopicPartition> partitions) {}
}
