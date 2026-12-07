package com.codeja.master_acdc.ordering.infrastructure.adapters.in.messaging;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.codeja.master_acdc.ordering.application.OrderProjectionRejectedException;
import java.nio.file.Path;
import java.time.Instant;
import java.util.List;
import java.util.function.Consumer;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.MethodSource;
import org.junit.jupiter.params.provider.ValueSource;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ObjectNode;

class OrderSupportEventMapperTest {
  private static final JsonMapper JSON = JsonMapper.builder().build();

  @Test
  void should_keep_exact_progress_when_reading_approved_example() {
    var example = example();
    example.put("future", true);
    payload(example).put("future", true);
    var event = map(example).orElseThrow();
    assertThat(event.header().eventId().toString()).isEqualTo(example.path("eventId").asText());
    assertThat(event.header().orderId().toString()).isEqualTo(example.path("orderId").asText());
    assertThat(event.header().type()).isEqualTo("OrderCheckoutProgressed");
    assertThat(event.header().aggregateVersion()).isEqualTo(1);
    assertThat(event.header().occurredAt()).isEqualTo(Instant.parse("2026-12-07T10:15:30Z"));
    assertThat(event.rejection()).isEmpty();
    var progress = event.checkout().orElseThrow();
    assertThat(progress.sagaId().toString()).isEqualTo(payload(example).path("sagaId").asText());
    assertThat(progress.sagaVersion()).isEqualTo(7);
    assertThat(progress.stepIndex()).isZero();
    assertThat(progress.step()).isEqualTo("COMPENSATION_STUCK");
    assertThat(progress.snapshot().state()).isEqualTo("COMPENSATION_STUCK");
    assertThat(progress.snapshot().retries()).isEqualTo(3);
    assertThat(progress.snapshot().reason()).contains("PAYMENT_TIMEOUT");
    assertThat(progress.snapshot().compensationStep()).contains("REFUND_PAYMENT");
    assertThat(progress.snapshot().deadline()).isEmpty();
    assertThat(map(example)).contains(event);
    assertThat(OrderProjectionEventMapper.toEvent(message(example))).isEmpty();
  }

  @ParameterizedTest
  @ValueSource(
      strings = {
        "order-placed",
        "order-payment-started",
        "order-payment-abandoned",
        "order-confirmed",
        "order-cancelled",
        "order-refunded",
        "order-rejected"
      })
  void should_keep_lifecycle_identity_when_mapping_existing_contract(String name) {
    var tree =
        (ObjectNode) JSON.readTree(Path.of("api", "events", name + ".v1.example.json").toFile());
    var event = map(tree).orElseThrow();
    assertThat(event.header().type()).isEqualTo(tree.path("type").asText());
    assertThat(event.checkout()).isEmpty();
    if ("order-rejected".equals(name)) {
      var rejection = event.rejection().orElseThrow();
      assertThat(rejection.reason()).isEqualTo(tree.path("payload").path("reason").asText());
      assertThat(rejection.sagaId().toString())
          .isEqualTo(tree.path("payload").path("sagaId").asText());
    } else {
      assertThat(event.rejection()).isEmpty();
    }
  }

  @ParameterizedTest
  @ValueSource(
      strings = {
        "RESERVING_STOCK",
        "CAPTURING_PAYMENT",
        "COMPLETED",
        "FAILED",
        "REFUNDING_PAYMENT",
        "RELEASING_STOCK",
        "COMPENSATION_STUCK"
      })
  void should_map_only_present_snapshot_fields_when_state_is_valid(String state) {
    var tree = example();
    var body = payload(tree);
    body.put("state", state).put("retries", "COMPENSATION_STUCK".equals(state) ? 3 : 0);
    body.remove(List.of("reason", "compensationStep", "deadline"));
    if (List.of("REFUNDING_PAYMENT", "RELEASING_STOCK", "COMPENSATION_STUCK", "FAILED")
        .contains(state)) {
      body.put("reason", "PAYMENT_TIMEOUT");
    }
    if (List.of("REFUNDING_PAYMENT", "RELEASING_STOCK", "COMPENSATION_STUCK").contains(state)) {
      body.put(
          "compensationStep", "RELEASING_STOCK".equals(state) ? "RELEASE_STOCK" : "REFUND_PAYMENT");
    }
    if (!List.of("COMPLETED", "FAILED", "COMPENSATION_STUCK").contains(state)) {
      body.put("deadline", "2026-12-07T11:16:30+01:00");
    }
    var snapshot = map(tree).orElseThrow().checkout().orElseThrow().snapshot();
    assertThat(snapshot.state()).isEqualTo(state);
    assertThat(snapshot.reason().isPresent()).isEqualTo(body.has("reason"));
    assertThat(snapshot.compensationStep().isPresent()).isEqualTo(body.has("compensationStep"));
    assertThat(snapshot.deadline())
        .isEqualTo(
            body.has("deadline")
                ? java.util.Optional.of(Instant.parse("2026-12-07T10:16:30Z"))
                : java.util.Optional.empty());
  }

  @ParameterizedTest
  @MethodSource("invalidProgress")
  void should_reject_before_writing_when_progress_is_invalid(Consumer<ObjectNode> mutation) {
    var tree = example();
    mutation.accept(tree);
    assertThatThrownBy(() -> map(tree)).isInstanceOf(OrderProjectionRejectedException.class);
  }

  @ParameterizedTest
  @ValueSource(strings = {"sagaId", "reason"})
  void should_reject_rejection_metadata_when_required_field_is_missing(String field) {
    var tree =
        (ObjectNode) JSON.readTree(Path.of("api/events/order-rejected.v1.example.json").toFile());
    payload(tree).remove(field);
    assertThatThrownBy(() -> map(tree)).isInstanceOf(OrderProjectionRejectedException.class);
  }

  @Test
  void should_ignore_unrelated_type_when_contract_version_is_supported() {
    var tree = example();
    tree.put("type", "FutureOrderEvent");
    assertThat(map(tree)).isEmpty();
  }

  static Stream<Consumer<ObjectNode>> invalidProgress() {
    Stream<Consumer<ObjectNode>> missing =
        Stream.of(
                "sagaId",
                "sagaVersion",
                "stepIndex",
                "step",
                "state",
                "retries",
                "reason",
                "compensationStep")
            .map(field -> tree -> payload(tree).remove(field));
    Stream<Consumer<ObjectNode>> nulls =
        Stream.of(
                "sagaId",
                "sagaVersion",
                "stepIndex",
                "step",
                "state",
                "retries",
                "reason",
                "compensationStep",
                "deadline")
            .map(field -> tree -> payload(tree).putNull(field));
    return Stream.concat(Stream.concat(missing, nulls), invalidValues());
  }

  private static Stream<Consumer<ObjectNode>> invalidValues() {
    return Stream.of(
        tree -> tree.put("version", 99),
        tree -> tree.putNull("eventId"),
        tree -> tree.putNull("orderId"),
        tree -> tree.putNull("occurredAt"),
        tree -> tree.put("aggregateVersion", 0),
        tree -> tree.putNull("payload"),
        tree -> tree.put("payload", "not-object"),
        tree -> payload(tree).put("sagaId", "1-1-1-1-1"),
        tree -> payload(tree).put("sagaVersion", 0),
        tree -> payload(tree).put("sagaVersion", 2147483648L),
        tree -> payload(tree).put("sagaVersion", 1.5),
        tree -> payload(tree).put("stepIndex", -1),
        tree -> payload(tree).put("stepIndex", 2),
        tree -> payload(tree).put("stepIndex", "0"),
        tree -> payload(tree).put("step", "OTHER"),
        tree -> payload(tree).put("state", "PAID"),
        tree -> payload(tree).put("retries", -1),
        tree -> payload(tree).put("retries", 4),
        tree -> payload(tree).put("retries", 2),
        tree -> payload(tree).put("reason", "RESERVATION_CANCELLED"),
        tree -> payload(tree).put("compensationStep", "CAPTURE_PAYMENT"),
        tree -> payload(tree).put("deadline", "2026-12-07T10:15:30"),
        tree -> payload(tree).put("deadline", "2026-12-07T10:15:30Z"),
        tree ->
            payload(tree)
                .put("state", "REFUNDING_PAYMENT")
                .put("deadline", "2026-12-07T10:16:30Z")
                .put("compensationStep", "RELEASE_STOCK"),
        tree ->
            payload(tree)
                .put("state", "REFUNDING_PAYMENT")
                .put("deadline", "2026-12-07T10:16:30Z")
                .put("reason", "PAYMENT_DECLINED"),
        tree ->
            payload(tree).put("state", "RELEASING_STOCK").put("deadline", "2026-12-07T10:16:30Z"),
        tree -> payload(tree).put("state", "COMPLETED"));
  }

  private static java.util.Optional<
          com.codeja.master_acdc.ordering.application.port.OrderSupportProjectionEvent>
      map(ObjectNode tree) {
    return OrderSupportEventMapper.toEvent(message(tree));
  }

  private static OrderEventMessage message(ObjectNode tree) {
    return JSON.treeToValue(tree, OrderEventMessage.class);
  }

  private static ObjectNode example() {
    return (ObjectNode)
        JSON.readTree(Path.of("api/events/order-checkout-progressed.v1.example.json").toFile());
  }

  private static ObjectNode payload(ObjectNode tree) {
    return (ObjectNode) tree.path("payload");
  }
}
