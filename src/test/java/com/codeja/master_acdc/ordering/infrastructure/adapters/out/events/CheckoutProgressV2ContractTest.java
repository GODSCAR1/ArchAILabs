package com.codeja.master_acdc.ordering.infrastructure.adapters.out.events;

import static org.assertj.core.api.Assertions.assertThat;

import com.networknt.schema.Schema;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.function.Consumer;
import java.util.stream.Stream;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.MethodSource;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.node.ObjectNode;

class CheckoutProgressV2ContractTest extends OrderEventsContractSupport {
  private static final String TYPE = "OrderCheckoutProgressed";
  private static final String V2 = "order-checkout-progressed.v2";

  @Test
  @DisplayName("Progreso v2 representa solicitud aviso y factura emitida")
  void should_accept_invoice_steps_when_validating_progress_v2_contract() {
    assertThat(contractFailures(EVENTS)).isEmpty();
    var warning = exampleV2();
    assertThat(errorsV2(warning)).isEmpty();
    assertThat(warning.path("version").asInt()).isEqualTo(2);
    assertThat(warning.path("payload").path("step").asText()).isEqualTo("INVOICE_RETRY_WARNING");
    assertThat(warning.path("payload").path("state").asText()).isEqualTo("ISSUING_INVOICE");
    assertThat(warning.path("payload").path("retries").asInt()).isEqualTo(3);
    assertThat(warning.path("payload").has("deadline")).isTrue();
    assertThat(errorsV2(progress("INVOICE_REQUESTED", "ISSUING_INVOICE", 0, true))).isEmpty();
    assertThat(errorsV2(progress("INVOICE_ISSUED", "COMPLETED", 5, false))).isEmpty();
    assertThat(errorsV2(progress("INVOICE_ISSUED", "COMPLETED", 2147483647, false))).isEmpty();
    var compensation = exampleV2();
    payload(compensation).put("compensationStep", "REFUND_PAYMENT");
    payload(compensation).put("retries", 4);
    assertThat(errorsV2(compensation)).as("una compensación sigue limitada a tres").isNotEmpty();
  }

  @Test
  @DisplayName("Progreso v1 no adopta vocabulario de factura")
  void should_keep_progress_v1_intact_when_invoice_vocabulary_is_used() {
    var v1 = example(TYPE);
    assertThat(errors(TYPE, v1)).isEmpty();
    assertThat(exampleV2().path("version").asInt()).isEqualTo(2);
    Path source = Path.of("api/events/order-checkout-progressed.v2.example.json");
    try {
      assertThat(
              Files.readAllBytes(
                  Path.of("src/test/resources/events/order-checkout-progressed.v2.example.json")))
          .isEqualTo(Files.readAllBytes(source));
      assertThat(
              Files.readAllBytes(
                  Path.of(
                      "catalog-service/src/test/resources/events/order-checkout-progressed.v2.example.json")))
          .isEqualTo(Files.readAllBytes(source));
    } catch (java.io.IOException e) {
      throw new java.io.UncheckedIOException(e);
    }
    for (String step : List.of("INVOICE_REQUESTED", "INVOICE_RETRY_WARNING", "INVOICE_ISSUED")) {
      var v1WithInvoice = example(TYPE);
      payload(v1WithInvoice).put("step", step);
      payload(v1WithInvoice).put("state", "ISSUING_INVOICE");
      assertThat(errors(TYPE, v1WithInvoice)).as(step).isNotEmpty();
    }
  }

  @ParameterizedTest
  @MethodSource("invalidV2")
  @DisplayName("Progreso v2 incoherente se rechaza")
  void should_reject_progress_v2_when_contract_combination_is_incoherent(
      Consumer<ObjectNode> mutation) {
    ObjectNode event = exampleV2();
    mutation.accept(event);
    assertThat(errorsV2(event)).isNotEmpty();
  }

  static Stream<Consumer<ObjectNode>> invalidV2() {
    return Stream.of(
        tree -> payload(tree).put("step", "INVOICE_UNKNOWN"),
        tree -> payload(tree).put("state", "PAID"),
        tree -> payload(tree).put("retries", -1),
        tree -> payload(tree).put("retries", 2),
        tree -> payload(tree).put("retries", 1.5),
        tree -> payload(tree).remove("deadline"),
        tree -> payload(tree).put("deadline", "2026-12-08T10:02:00"),
        tree -> progress(tree, "INVOICE_ISSUED", "COMPLETED", 0, true),
        tree -> payload(tree).put("reason", "PAYMENT_TIMEOUT"),
        tree -> payload(tree).put("compensationStep", "REFUND_PAYMENT"),
        tree -> progress(tree, "PAYMENT_CAPTURED", "COMPLETED", 0, false),
        tree -> progress(tree, "INVOICE_REQUESTED", "ISSUING_INVOICE", 1, true),
        tree -> progress(tree, "CHECKOUT_STARTED", "ISSUING_INVOICE", 0, true),
        tree -> payload(tree).put("stepIndex", 2),
        tree -> tree.put("version", 99));
  }

  @Test
  @DisplayName("Solo el progreso incorpora versión contractual dos")
  void should_accept_only_progress_when_lifecycle_contract_uses_version_two() {
    var confirmed = example("OrderConfirmed");
    confirmed.put("version", 2);
    assertThat(errors("OrderConfirmed", confirmed)).isNotEmpty();
    var progressV2 = exampleV2();
    assertThat(progressV2.path("type").asText()).isEqualTo(TYPE);
    assertThat(progressV2.path("version").asInt()).isEqualTo(2);
    assertThat(errorsV2(progressV2)).isEmpty();
  }

  private static ObjectNode progress(String step, String state, int retries, boolean deadline) {
    ObjectNode event = exampleV2();
    progress(event, step, state, retries, deadline);
    return event;
  }

  private static void progress(
      ObjectNode event, String step, String state, int retries, boolean deadline) {
    var payload = payload(event);
    payload.put("step", step);
    payload.put("state", state);
    payload.put("retries", retries);
    if (deadline) {
      payload.put("deadline", "2026-12-08T10:02:00Z");
    } else {
      payload.remove("deadline");
    }
  }

  private static ObjectNode exampleV2() {
    return (ObjectNode) read(EVENTS.resolve(V2 + ".example.json"));
  }

  private static List<String> errorsV2(JsonNode event) {
    Schema schema = REGISTRY.getSchema(read(EVENTS.resolve(V2 + ".schema.json")));
    return schema.validate(event).stream()
        .map(error -> error.getInstanceLocation() + " " + error.getMessage())
        .toList();
  }
}
