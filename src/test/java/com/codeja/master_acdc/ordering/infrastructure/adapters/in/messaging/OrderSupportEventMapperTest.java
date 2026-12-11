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
  @ValueSource(strings = {"PAYMENT_GATEWAY_UNAVAILABLE", "PAYMENT_CAPACITY_EXCEEDED"})
  void should_accept_unavailability_reason_when_progress_is_valid(String reason) {
    var tree = example();
    payload(tree).put("reason", reason);

    var progress = map(tree).orElseThrow().checkout().orElseThrow();

    assertThat(progress.snapshot().reason()).contains(reason);
  }

  @ParameterizedTest
  @ValueSource(strings = {"PAYMENT_GATEWAY_UNAVAILABLE", "PAYMENT_CAPACITY_EXCEEDED"})
  void should_accept_unavailability_reason_when_rejection_is_valid(String reason) {
    var tree =
        (ObjectNode) JSON.readTree(Path.of("api/events/order-rejected.v1.example.json").toFile());
    payload(tree).put("reason", reason);

    var rejection = map(tree).orElseThrow().rejection().orElseThrow();

    assertThat(rejection.reason()).isEqualTo(reason);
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

  @Test
  void should_keep_invoice_wait_when_reading_progress_v2_example() {
    var example = exampleV2();
    var event = map(example).orElseThrow();
    var progress = event.checkout().orElseThrow();
    assertThat(progress.step()).isEqualTo("INVOICE_RETRY_WARNING");
    assertThat(progress.snapshot().state()).isEqualTo("ISSUING_INVOICE");
    assertThat(progress.snapshot().retries()).isEqualTo(3);
    assertThat(progress.snapshot().deadline()).isPresent();
    assertThat(progress.snapshot().reason()).isEmpty();
    assertThat(progress.snapshot().compensationStep()).isEmpty();
    assertThat(OrderProjectionEventMapper.toEvent(message(example))).isEmpty();
  }

  @Test
  void should_accept_observed_invoice_counter_when_progress_v2_is_issued() {
    var issued = issuedV2(5);
    var snapshot = map(issued).orElseThrow().checkout().orElseThrow().snapshot();
    assertThat(snapshot.state()).isEqualTo("COMPLETED");
    assertThat(snapshot.retries()).isEqualTo(5);
    assertThat(snapshot.deadline()).isEmpty();
    assertThat(
            map(issuedV2(Integer.MAX_VALUE))
                .orElseThrow()
                .checkout()
                .orElseThrow()
                .snapshot()
                .retries())
        .isEqualTo(Integer.MAX_VALUE);
    assertThat(
            map(invoiceRequestedV2()).orElseThrow().checkout().orElseThrow().snapshot().retries())
        .isZero();
  }

  @Test
  void should_reject_invoice_vocabulary_when_progress_is_v1() {
    var tree = example();
    payload(tree).put("step", "INVOICE_REQUESTED").put("state", "ISSUING_INVOICE");
    assertThatThrownBy(() -> map(tree)).isInstanceOf(OrderProjectionRejectedException.class);
  }

  @ParameterizedTest
  @MethodSource("invalidV2")
  void should_reject_before_writing_when_progress_v2_is_incoherent(Consumer<ObjectNode> mutation) {
    var tree = exampleV2();
    mutation.accept(tree);
    assertThatThrownBy(() -> map(tree)).isInstanceOf(OrderProjectionRejectedException.class);
  }

  static Stream<Consumer<ObjectNode>> invalidV2() {
    return Stream.of(
        tree -> payload(tree).remove("deadline"),
        tree -> payload(tree).put("retries", 2),
        tree -> payload(tree).put("retries", -1),
        tree -> payload(tree).put("retries", 1.5),
        tree -> payload(tree).put("state", "PAID"),
        tree -> payload(tree).put("step", "INVOICE_UNKNOWN"),
        tree -> payload(tree).put("step", "STOCK_RESERVED"),
        tree -> payload(tree).put("reason", "PAYMENT_TIMEOUT"),
        tree -> payload(tree).put("compensationStep", "REFUND_PAYMENT"),
        tree -> tree.put("version", 99),
        tree -> issuedWithDeadline(tree),
        tree -> issuedWithReason(tree),
        tree -> compensation(tree, 4));
  }

  private static void issuedWithDeadline(ObjectNode tree) {
    issued(tree, 5);
    payload(tree).put("deadline", "2026-12-08T10:02:00Z");
  }

  private static void issuedWithReason(ObjectNode tree) {
    issued(tree, 5);
    payload(tree).put("reason", "PAYMENT_TIMEOUT");
  }

  @Test
  void should_keep_compensation_limit_when_progress_v2_compensates() {
    assertThat(map(compensationV2(3)).orElseThrow().checkout().orElseThrow().snapshot().retries())
        .isEqualTo(3);
    assertThatThrownBy(() -> map(compensationV2(4)))
        .isInstanceOf(OrderProjectionRejectedException.class);
  }

  private static void compensation(ObjectNode tree, int retries) {
    payload(tree)
        .put("step", "REFUND_STARTED")
        .put("state", "REFUNDING_PAYMENT")
        .put("retries", retries)
        .put("reason", "PAYMENT_TIMEOUT")
        .put("compensationStep", "REFUND_PAYMENT")
        .put("deadline", "2026-12-08T10:02:00Z");
  }

  private static ObjectNode compensationV2(int retries) {
    var tree = exampleV2();
    compensation(tree, retries);
    return tree;
  }

  private static void issued(ObjectNode tree, int retries) {
    payload(tree)
        .put("step", "INVOICE_ISSUED")
        .put("state", "COMPLETED")
        .put("retries", retries)
        .remove(List.of("reason", "compensationStep", "deadline"));
  }

  private static ObjectNode issuedV2(int retries) {
    var tree = exampleV2();
    issued(tree, retries);
    return tree;
  }

  private static ObjectNode invoiceRequestedV2() {
    var tree = exampleV2();
    payload(tree).put("step", "INVOICE_REQUESTED").put("retries", 0);
    return tree;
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

  private static ObjectNode exampleV2() {
    return (ObjectNode)
        JSON.readTree(Path.of("api/events/order-checkout-progressed.v2.example.json").toFile());
  }

  private static ObjectNode payload(ObjectNode tree) {
    return (ObjectNode) tree.path("payload");
  }
}
