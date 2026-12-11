package com.codeja.master_acdc.ordering.infrastructure.adapters.out.events;

import static org.assertj.core.api.Assertions.assertThat;

import com.codeja.master_acdc.ordering.domain.checkout.CheckoutFailure;
import com.codeja.master_acdc.ordering.domain.checkout.CheckoutFailureReason;
import com.codeja.master_acdc.ordering.domain.checkout.CheckoutProgress;
import com.codeja.master_acdc.ordering.domain.checkout.CheckoutState;
import com.codeja.master_acdc.ordering.domain.checkout.CheckoutStep;
import com.codeja.master_acdc.ordering.domain.checkout.CompensationStep;
import com.codeja.master_acdc.ordering.domain.event.OrderCheckoutProgressed;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.time.Instant;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.function.Consumer;
import java.util.stream.Stream;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
import tools.jackson.databind.node.ObjectNode;

class CheckoutProgressContractTest extends OrderEventsContractSupport {
  private static final String TYPE = "OrderCheckoutProgressed";
  // Fingerprints de los blobs Git previos; CRLF del checkout se normaliza a LF, nada más.
  private static final Map<String, String> PREVIOUS =
      Map.ofEntries(
          Map.entry(
              "order-cancelled.v1.example.json",
              "8ff719baaca4400f7ab186fe7619db121061709057bd054e3a01363d8ac790cb"),
          Map.entry(
              "order-cancelled.v1.schema.json",
              "d4d19a6fed17acada10644415f54350091daad77130ce5f2ef7b4bc42eafe46b"),
          Map.entry(
              "order-confirmed.v1.example.json",
              "976a75c83df7665f9596714489beeb970857315a53fbb4e1fac4dc1ebbef198f"),
          Map.entry(
              "order-confirmed.v1.schema.json",
              "15b61094e0773a6e30955f1f985245c717a7219253dfe9da2f20528f3f4cf94f"),
          Map.entry(
              "order-payment-abandoned.v1.example.json",
              "d3ff4c5e8431bc1843dc52e32977c3bf03feb90f957f4b7278408d3df85a9c4e"),
          Map.entry(
              "order-payment-abandoned.v1.schema.json",
              "611c75447c2e69cb5c7a79e83367b3cfb702498a197e8fd46fb97d4a893f8a97"),
          Map.entry(
              "order-payment-started.v1.example.json",
              "0dccd29c6a1e272eb8acb106c0b88756c02e2eb4555d0571bfd9d6a1a174cc37"),
          Map.entry(
              "order-payment-started.v1.schema.json",
              "da2ff352a7a960d9f2e7fba6740c23e533b8ca16bdf3dcf1a91ff98741fb2fbb"),
          Map.entry(
              "order-placed.v1.example.json",
              "43ff4bae68de5ded581fef8a9990e779032c28beed0e9434b0c3647fca50ec79"),
          Map.entry(
              "order-placed.v1.schema.json",
              "8cb1341994a592212a4e7d1523712e13cc24df54550977a687cae691268e2254"),
          Map.entry(
              "order-refunded.v1.example.json",
              "8f330d53e9e216835a0185c22f8867894f012851b1c40194af005332cb274dce"),
          Map.entry(
              "order-refunded.v1.schema.json",
              "f07a5ec33bd11fc4e54a9b8591609d00b8d302081292bcdd7a2e643c622f7e88"),
          Map.entry(
              "order-rejected.v1.example.json",
              "4f2eb37905cefa77f5ea4d7ce8c17bae7f4ffeca15be0d236285867e77209aab"),
          Map.entry(
              "order-rejected.v1.schema.json",
              "a4939852c5e474109d4bd0c739d89e5b3b4c4f56811a996a484aca1e2be7757b"));

  @Test
  @DisplayName("Progreso v1 valida sin infraestructura")
  void should_validate_schema_and_example_when_progress_contract_is_current() throws Exception {
    assertThat(contractFailures(EVENTS)).isEmpty();
    ObjectNode event = example(TYPE);
    event.put("future", "additive");
    payload(event).put("future", "additive");
    assertThat(errors(TYPE, event)).isEmpty();
    var source = Path.of("api/events/order-checkout-progressed.v1.example.json");
    assertThat(
            Files.readAllBytes(
                Path.of("src/test/resources/events/order-checkout-progressed.v1.example.json")))
        .isEqualTo(Files.readAllBytes(source));
    assertThat(
            Files.readAllBytes(
                Path.of(
                    "catalog-service/src/test/resources/events/order-checkout-progressed.v1.example.json")))
        .isEqualTo(Files.readAllBytes(source));
  }

  @ParameterizedTest
  @MethodSource("producedSteps")
  @DisplayName("Progreso v2 activo valida sin infraestructura")
  void should_validate_producer_serialization_when_each_step_is_emitted(
      String step, CheckoutState state, int retries, String reason, String compensation) {
    var event = produced(step, state, retries, reason, compensation);
    var rows = CheckoutEventsOutboxMapper.rows(List.of(event), 7, 3);
    assertThat(rows).hasSize(1);
    ObjectNode message =
        (ObjectNode)
            JSON.readTree(
                CheckoutEventsOutboxMapper.message(
                    rows.getFirst(), UUID.fromString("3bbf34f2-a3b8-48e3-9a48-447c406e78b2")));
    assertThat(message.path("version").asInt()).isEqualTo(2);
    assertThat(errorsV2(message)).isEmpty();
    assertThat(message.path("aggregateVersion").asInt()).isEqualTo(3);
    assertThat(message.path("payload").path("sagaVersion").asInt()).isEqualTo(7);
    assertThat(message.path("payload").path("step").asText()).isEqualTo(step);
    assertThat(message.path("payload").path("state").asText()).isEqualTo(state.name());
    assertThat(message.path("payload").path("retries").asInt()).isEqualTo(retries);
    assertThat(message.path("payload").path("reason").isMissingNode()).isEqualTo(reason == null);
    assertThat(message.path("payload").path("compensationStep").isMissingNode())
        .isEqualTo(compensation == null);
    assertThat(JSON.readTree(rows.getFirst().payload()).path("eventId").isMissingNode()).isTrue();
  }

  static Stream<Arguments> producedSteps() {
    return Stream.concat(activeSteps(), compensationSteps());
  }

  static Stream<Arguments> activeSteps() {
    return Stream.of(
        Arguments.of("CHECKOUT_STARTED", CheckoutState.RESERVING_STOCK, 0, null, null),
        Arguments.of("STOCK_RESERVED", CheckoutState.CAPTURING_PAYMENT, 0, null, null),
        Arguments.of("STOCK_REJECTED", CheckoutState.FAILED, 0, "INSUFFICIENT_STOCK", null),
        Arguments.of("PAYMENT_CAPTURED", CheckoutState.ISSUING_INVOICE, 0, null, null),
        Arguments.of("INVOICE_REQUESTED", CheckoutState.ISSUING_INVOICE, 0, null, null),
        Arguments.of("INVOICE_RETRY_WARNING", CheckoutState.ISSUING_INVOICE, 3, null, null),
        Arguments.of("INVOICE_ISSUED", CheckoutState.COMPLETED, 5, null, null),
        Arguments.of(
            "PAYMENT_DECLINED",
            CheckoutState.RELEASING_STOCK,
            0,
            "PAYMENT_DECLINED",
            "RELEASE_STOCK"),
        Arguments.of(
            "INVENTORY_TIMEOUT",
            CheckoutState.RELEASING_STOCK,
            0,
            "INVENTORY_TIMEOUT",
            "RELEASE_STOCK"));
  }

  static Stream<Arguments> compensationSteps() {
    return Stream.concat(compensationStarts(), compensationOutcomes());
  }

  static Stream<Arguments> compensationStarts() {
    return Stream.of(
        Arguments.of(
            "PAYMENT_TIMEOUT",
            CheckoutState.REFUNDING_PAYMENT,
            0,
            "PAYMENT_TIMEOUT",
            "REFUND_PAYMENT"),
        Arguments.of(
            "REFUND_STARTED",
            CheckoutState.REFUNDING_PAYMENT,
            0,
            "PAYMENT_TIMEOUT",
            "REFUND_PAYMENT"),
        Arguments.of(
            "RELEASE_STARTED",
            CheckoutState.RELEASING_STOCK,
            0,
            "PAYMENT_TIMEOUT",
            "RELEASE_STOCK"),
        Arguments.of(
            "PAYMENT_REFUNDED",
            CheckoutState.RELEASING_STOCK,
            0,
            "PAYMENT_TIMEOUT",
            "RELEASE_STOCK"));
  }

  static Stream<Arguments> compensationOutcomes() {
    return Stream.of(
        Arguments.of("STOCK_RELEASED", CheckoutState.FAILED, 0, "PAYMENT_TIMEOUT", null),
        Arguments.of(
            "COMPENSATION_RETRIED",
            CheckoutState.REFUNDING_PAYMENT,
            1,
            "PAYMENT_TIMEOUT",
            "REFUND_PAYMENT"),
        Arguments.of(
            "COMPENSATION_STUCK",
            CheckoutState.COMPENSATION_STUCK,
            3,
            "PAYMENT_TIMEOUT",
            "REFUND_PAYMENT"),
        Arguments.of(
            "COMPENSATION_RELAUNCHED",
            CheckoutState.REFUNDING_PAYMENT,
            0,
            "PAYMENT_TIMEOUT",
            "REFUND_PAYMENT"));
  }

  private static OrderCheckoutProgressed produced(
      String step, CheckoutState state, int retries, String reason, String compensation) {
    boolean waiting =
        state == CheckoutState.RESERVING_STOCK
            || state == CheckoutState.CAPTURING_PAYMENT
            || state == CheckoutState.ISSUING_INVOICE
            || state == CheckoutState.REFUNDING_PAYMENT
            || state == CheckoutState.RELEASING_STOCK;
    var failure =
        new CheckoutFailure(
            Optional.ofNullable(reason).map(CheckoutFailureReason::valueOf),
            Optional.ofNullable(compensation).map(CompensationStep::valueOf));
    var progress =
        new CheckoutProgress(
            state,
            waiting ? Optional.of(Instant.parse("2026-12-07T10:16:30Z")) : Optional.empty(),
            retries,
            failure,
            state != CheckoutState.RESERVING_STOCK);
    return new OrderCheckoutProgressed(
        UUID.randomUUID(),
        UUID.randomUUID(),
        CheckoutStep.valueOf(step),
        progress,
        Instant.parse("2026-12-07T10:15:30Z"));
  }

  @Test
  @DisplayName("Progreso con motivo de indisponibilidad valida")
  void should_accept_unavailable_reasons_when_validating_progress_v1_and_v2() {
    assertThat(contractFailures(EVENTS)).isEmpty();

    for (String reason : List.of("PAYMENT_GATEWAY_UNAVAILABLE", "PAYMENT_CAPACITY_EXCEEDED")) {
      ObjectNode v1 = failedProgress(reason);
      assertThat(errors(TYPE, v1)).as("v1 %s", reason).isEmpty();
      ObjectNode v2 = failedProgress(reason);
      v2.put("version", 2);
      assertThat(errorsV2(v2)).as("v2 %s", reason).isEmpty();
    }

    for (String previous :
        List.of(
            "INSUFFICIENT_STOCK",
            "UNKNOWN_PRODUCT",
            "PAYMENT_DECLINED",
            "INVENTORY_TIMEOUT",
            "PAYMENT_TIMEOUT")) {
      ObjectNode v1 = failedProgress(previous);
      assertThat(errors(TYPE, v1)).as("motivo previo v1 %s", previous).isEmpty();
      ObjectNode v2 = failedProgress(previous);
      v2.put("version", 2);
      assertThat(errorsV2(v2)).as("motivo previo v2 %s", previous).isEmpty();
    }
  }

  private static ObjectNode failedProgress(String reason) {
    ObjectNode event = example(TYPE);
    var payload = payload(event);
    payload.put("step", "PAYMENT_DECLINED");
    payload.put("state", "FAILED");
    payload.put("reason", reason);
    payload.put("retries", 0);
    payload.remove("deadline");
    payload.remove("compensationStep");
    return event;
  }

  @Test
  @DisplayName("Nuevo contrato no reescribe los siete anteriores")
  void should_preserve_previous_blobs_when_adding_progress_contract() throws Exception {
    for (var previous : PREVIOUS.entrySet()) {
      byte[] bytes =
          Files.readString(contractFile(previous.getKey()))
              .replace("\r\n", "\n")
              .getBytes(StandardCharsets.UTF_8);
      assertThat(HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes)))
          .as(previous.getKey())
          .isEqualTo(previous.getValue());
    }
    assertThat(expectedFiles()).hasSize(18).containsAll(PREVIOUS.keySet());
    String docs = Files.readString(Path.of("docs/events.md"));
    assertThat(docs)
        .contains(
            "`version` es la versión del contrato",
            "`aggregateVersion` observa la versión actual",
            "`payload.sagaVersion`",
            "`payload.stepIndex`",
            "No se cambia la forma de ningún contrato publicado");
  }

  @ParameterizedTest
  @MethodSource("invalidProgress")
  @DisplayName("Progreso incompleto o vocabulario desconocido no valida")
  void should_reject_invalid_progress_when_contract_field_is_incompatible(
      Consumer<ObjectNode> mutation) {
    ObjectNode event = example(TYPE);
    mutation.accept(event);
    assertThat(errors(TYPE, event)).isNotEmpty();
  }

  static Stream<Consumer<ObjectNode>> invalidProgress() {
    Stream<Consumer<ObjectNode>> envelope =
        Stream.of(
                "eventId",
                "type",
                "version",
                "occurredAt",
                "orderId",
                "aggregateVersion",
                "payload")
            .flatMap(field -> Stream.of(tree -> tree.remove(field), tree -> tree.putNull(field)));
    Stream<Consumer<ObjectNode>> required =
        Stream.of(
                "sagaId",
                "sagaVersion",
                "stepIndex",
                "step",
                "state",
                "retries",
                "reason",
                "compensationStep")
            .flatMap(
                field ->
                    Stream.of(
                        tree -> payload(tree).remove(field), tree -> payload(tree).putNull(field)));
    return Stream.concat(Stream.concat(envelope, required), invalidValues());
  }

  private static Path contractFile(String name) {
    Path base = EVENTS.toAbsolutePath().normalize();
    Path candidate = base.resolve(name).normalize();
    if (!candidate.startsWith(base)) {
      throw new IllegalArgumentException("Contract outside event directory");
    }
    return candidate;
  }

  private static Stream<Consumer<ObjectNode>> invalidValues() {
    return Stream.of(
        tree -> tree.put("eventId", "not-uuid"),
        tree -> tree.put("orderId", "not-uuid"),
        tree -> tree.put("version", 99),
        tree -> tree.put("type", "OrderConfirmed"),
        tree -> tree.put("occurredAt", "2026-12-07T10:15:30"),
        tree -> tree.put("aggregateVersion", 0),
        tree -> tree.put("aggregateVersion", 1.5),
        tree -> payload(tree).put("sagaId", "not-uuid"),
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
        tree -> payload(tree).putNull("deadline"),
        tree -> payload(tree).put("deadline", "2026-12-07T10:15:30"),
        tree -> payload(tree).put("deadline", "2026-12-07T10:15:30Z"),
        tree -> payload(tree).put("state", "REFUNDING_PAYMENT"),
        tree -> payload(tree).put("state", "COMPLETED"));
  }
}
