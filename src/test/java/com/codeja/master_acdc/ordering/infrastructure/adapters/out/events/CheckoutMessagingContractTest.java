package com.codeja.master_acdc.ordering.infrastructure.adapters.out.events;

import static org.assertj.core.api.Assertions.assertThat;

import com.networknt.schema.Error;
import com.networknt.schema.Schema;
import com.networknt.schema.SchemaLocation;
import com.networknt.schema.SchemaRegistry;
import com.networknt.schema.SchemaRegistryConfig;
import com.networknt.schema.SpecificationVersion;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.math.BigDecimal;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Consumer;
import java.util.stream.Collectors;
import java.util.stream.Stream;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import tools.jackson.databind.DeserializationFeature;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ArrayNode;
import tools.jackson.databind.node.ObjectNode;

class CheckoutMessagingContractTest {
  private static final JsonMapper JSON =
      JsonMapper.builder().enable(DeserializationFeature.USE_BIG_DECIMAL_FOR_FLOATS).build();
  private static final Path EVENTS = Path.of("api", "events");
  private static final SchemaRegistry REGISTRY =
      SchemaRegistry.withDefaultDialect(
          SpecificationVersion.DRAFT_2020_12,
          builder ->
              builder
                  .nodeReader(nodeReader -> nodeReader.jsonMapper(JSON))
                  .schemaRegistryConfig(
                      SchemaRegistryConfig.builder().formatAssertionsEnabled(true).build()));
  private static final Schema METASCHEMA =
      REGISTRY.getSchema(SchemaLocation.of("https://json-schema.org/draft/2020-12/schema"));
  private static final Map<String, String> CONTRACTS = contracts();
  private static final Set<String> COMMANDS =
      Set.of("ReserveStock", "ReleaseStock", "CapturePayment", "RefundPayment");
  private static final List<String> LOCAL_COMMANDS =
      List.of("ConfirmOrder", "RejectOrder", "AlertCompensationStuck");

  @Test
  @DisplayName("Diez tipos remotos tienen esquema y ejemplo")
  void should_have_schema_and_example_when_inspecting_checkout_contracts() {
    assertThat(CONTRACTS.keySet())
        .containsExactly(
            "ReserveStock",
            "ReleaseStock",
            "CapturePayment",
            "RefundPayment",
            "StockReserved",
            "StockRejected",
            "StockReleased",
            "PaymentCaptured",
            "PaymentDeclined",
            "PaymentUnavailable",
            "PaymentRefunded",
            "InvoiceIssued");
    assertThat(CONTRACTS.keySet()).doesNotContainAnyElementsOf(LOCAL_COMMANDS);
    assertThat(contractFailures(EVENTS)).isEmpty();
    CONTRACTS.forEach(
        (type, file) -> {
          var schema = read(EVENTS.resolve(file + ".schema.json"));
          assertThat(schema.path("properties").path("type").path("const").asText()).isEqualTo(type);
          assertThat(schema.path("properties").path("version").path("const").asInt()).isEqualTo(1);
        });
  }

  @Test
  @DisplayName("Sobre distingue comandos de respuestas")
  void should_distinguish_commands_from_replies_when_validating_examples() {
    CONTRACTS.keySet().forEach(type -> assertEnvelope(type, COMMANDS.contains(type)));
    assertThat(CONTRACTS.keySet()).hasSize(12);
    assertThat(COMMANDS).hasSize(4);
  }

  @Test
  @DisplayName("Sobre inválido se rechaza e identifica el campo")
  void should_reject_envelope_when_required_field_is_invalid() {
    for (String field :
        List.of("eventId", "sagaId", "orderId", "occurredAt", "version", "type", "payload")) {
      var event = example("ReserveStock");
      ((ObjectNode) event).remove(field);
      assertThat(errors("ReserveStock", event))
          .as("falta %s", field)
          .isNotEmpty()
          .anyMatch(error -> error.contains(field));
    }
    for (String field : List.of("eventId", "sagaId", "orderId")) {
      var event = example("ReserveStock");
      event.put(field, "no-es-un-uuid");
      assertThat(errors("ReserveStock", event))
          .as("uuid %s", field)
          .anyMatch(e -> e.contains(field));
    }
    assertRejected(
        "ReserveStock", event -> event.put("occurredAt", "2026-12-05 10:15"), "occurredAt");
    assertRejected("ReserveStock", event -> event.put("version", 99), "version");
    assertRejected("ReserveStock", event -> event.put("type", "StockReserved"), "type");
  }

  @Test
  @DisplayName("Reserva conserva productos y cantidades válidas")
  void should_keep_products_and_quantities_when_validating_reservation_example() {
    var reserve = example("ReserveStock");
    var lines = reserve.path("payload").path("lines");
    assertThat(errors("ReserveStock", reserve)).isEmpty();
    assertThat(lines).isNotEmpty();
    assertThat(lines.get(0).path("productId").asText()).isNotBlank();
    assertThat(lines.get(0).path("quantity").asInt()).isPositive();
    assertThat(productIds(reserve)).doesNotHaveDuplicates();
    assertThat(lines.get(0).has("customerName")).isFalse();
    assertThat(lines.get(0).has("productName")).isFalse();
  }

  @Test
  @DisplayName("Líneas y motivo incompatibles se rechazan")
  void should_reject_invalid_lines_or_reason_when_validating_checkout_messages() {
    assertRejected("ReserveStock", event -> payload(event).remove("lines"), "lines");
    assertRejected(
        "ReserveStock", event -> ((ArrayNode) payload(event).path("lines")).removeAll(), "lines");
    assertRejected("ReserveStock", event -> quantity(event, 0), "quantity");
    assertRejected("ReserveStock", event -> quantity(event, 1.5), "quantity");
    assertRejected(
        "StockRejected", event -> payload(event).put("reason", "PAYMENT_TIMEOUT"), "reason");
    assertRejected(
        "PaymentUnavailable", event -> payload(event).put("reason", "PAYMENT_DECLINED"), "reason");
    assertRejected("PaymentUnavailable", event -> payload(event).remove("reason"), "reason");

    var duplicated = example("ReserveStock");
    var lines = (ArrayNode) payload(duplicated).path("lines");
    lines.add(lines.get(0).deepCopy());
    assertThat(errors("ReserveStock", duplicated)).isEmpty();
    assertThat(new HashSet<>(productIds(duplicated))).hasSize(1);
  }

  @Test
  @DisplayName("Captura conserva importe exacto incluido cero")
  void should_keep_exact_amount_including_zero_when_validating_capture() {
    for (String total : List.of("25.30", "0", "99999999999999999.99")) {
      var capture = example("CapturePayment");
      payload(capture).put("total", new BigDecimal(total));
      assertThat(errors("CapturePayment", capture)).as(total).isEmpty();
      assertThat(payload(capture).path("total").decimalValue())
          .as(total)
          .isEqualByComparingTo(total);
    }
    var capture = example("CapturePayment");
    assertThat(payload(capture).path("currency").asText()).isEqualTo("EUR");
    assertThat(errors("CapturePayment", capture)).isEmpty();
  }

  @Test
  @DisplayName("Captura fuera de contrato se rechaza")
  void should_reject_capture_when_amount_or_currency_is_outside_contract() {
    assertRejected("CapturePayment", event -> payload(event).put("total", -1), "total");
    assertRejected("CapturePayment", event -> payload(event).put("total", "25.30"), "total");
    assertRejected(
        "CapturePayment", event -> payload(event).put("total", 100000000000000000L), "total");
    assertRejected(
        "CapturePayment", event -> payload(event).put("total", new BigDecimal("25.301")), "total");
    assertRejected("CapturePayment", event -> payload(event).put("currency", "eur"), "currency");
    assertRejected("CapturePayment", event -> payload(event).put("currency", "EURO"), "currency");
  }

  @Test
  @DisplayName("Pago no disponible conserva motivo y correlación")
  void should_keep_reason_and_correlation_when_payment_unavailable_example_is_validated() {
    var unavailable = example("PaymentUnavailable");

    assertThat(errors("PaymentUnavailable", unavailable)).isEmpty();
    assertThat(unavailable.path("type").asText()).isEqualTo("PaymentUnavailable");
    assertThat(unavailable.path("version").asInt()).isEqualTo(1);
    assertThat(unavailable.path("sagaId").asText()).isNotBlank();
    assertThat(payload(unavailable).path("reason").asText())
        .isIn("PAYMENT_GATEWAY_UNAVAILABLE", "PAYMENT_CAPACITY_EXCEEDED");
    assertThat(unavailable.has("orderId")).isFalse();
    assertThat(unavailable.has("amount")).isFalse();
    assertThat(unavailable.has("total")).isFalse();
    assertThat(unavailable.has("customerName")).isFalse();
    assertThat(unavailable.has("email")).isFalse();

    unavailable.put("traceId", "traza-1");
    payload(unavailable).put("canal", "web");
    assertThat(errors("PaymentUnavailable", unavailable))
        .as("el contrato admite campos adicionales")
        .isEmpty();
  }

  @Test
  @DisplayName("Ejemplos de checkout validan sin infraestructura")
  void should_validate_examples_without_infrastructure_when_evolving_additively(
      @TempDir Path temporary) {
    assertThat(contractFailures(EVENTS)).isEmpty();
    assertThat(contractFailures(copy(EVENTS, temporary.resolve("missing"), "sin-ejemplo")))
        .isNotEmpty();
    assertThat(contractFailures(copy(EVENTS, temporary.resolve("broken"), "roto"))).isNotEmpty();

    var reserve = example("ReserveStock");
    reserve.put("traceId", "traza-1");
    payload(reserve).put("canal", "web");
    ((ObjectNode) ((ArrayNode) payload(reserve).path("lines")).get(0)).put("unidad", "ud");
    assertThat(errors("ReserveStock", reserve)).isEmpty();
  }

  private static void assertEnvelope(String type, boolean command) {
    var event = example(type);
    assertThat(event.path("eventId").asText()).isNotBlank();
    assertThat(event.path("sagaId").asText()).isNotBlank();
    assertThat(event.path("type").asText()).isEqualTo(type);
    assertThat(event.path("version").asInt()).isEqualTo(1);
    assertThat(event.path("occurredAt").asText()).isNotBlank();
    assertThat(event.has("orderId")).isEqualTo(command);
    assertThat(event.has("aggregateVersion")).isFalse();
    assertThat(event.has("messageId")).isFalse();
    assertThat(event.has("causationId")).isFalse();
    assertThat(event.has("paymentId")).isFalse();
    assertThat(event.has("reservationId")).isFalse();
  }

  private static List<String> contractFailures(Path directory) {
    List<String> failures = new ArrayList<>();
    Set<String> expected = expectedFiles();
    Set<String> present = fileNames(directory);
    expected.stream()
        .filter(name -> !present.contains(name))
        .forEach(name -> failures.add("Falta " + name));
    CONTRACTS.forEach(
        (type, file) -> {
          Path schemaPath = directory.resolve(file + ".schema.json");
          Path examplePath = directory.resolve(file + ".example.json");
          if (!Files.exists(schemaPath) || !Files.exists(examplePath)) {
            return;
          }
          JsonNode schemaNode = read(schemaPath);
          failures.addAll(prefix(file, METASCHEMA.validate(schemaNode)));
          Schema schema = REGISTRY.getSchema(schemaNode);
          failures.addAll(prefix(file, schema.validate(read(examplePath))));
        });
    return failures;
  }

  private static void assertRejected(String type, Consumer<ObjectNode> mutation, String field) {
    ObjectNode event = example(type);
    mutation.accept(event);
    assertThat(errors(type, event)).as(type).isNotEmpty().anyMatch(error -> error.contains(field));
  }

  private static List<String> errors(String type, JsonNode event) {
    Path schemaPath = EVENTS.resolve(CONTRACTS.get(type) + ".schema.json");
    return REGISTRY.getSchema(read(schemaPath)).validate(event).stream()
        .map(error -> error.getInstanceLocation() + " " + error.getMessage())
        .toList();
  }

  private static void quantity(ObjectNode event, Number quantity) {
    var line = (ObjectNode) ((ArrayNode) payload(event).path("lines")).get(0);
    if (quantity instanceof Integer value) {
      line.put("quantity", value);
    } else {
      line.put("quantity", quantity.doubleValue());
    }
  }

  private static List<String> productIds(ObjectNode event) {
    List<String> productIds = new ArrayList<>();
    payload(event).path("lines").forEach(line -> productIds.add(line.path("productId").asText()));
    return productIds;
  }

  private static ObjectNode payload(ObjectNode event) {
    return (ObjectNode) event.path("payload");
  }

  private static ObjectNode example(String type) {
    return (ObjectNode) read(EVENTS.resolve(CONTRACTS.get(type) + ".example.json"));
  }

  private static Set<String> expectedFiles() {
    Set<String> names = new LinkedHashSet<>();
    CONTRACTS.values().forEach(file -> names.add(file + ".schema.json"));
    CONTRACTS.values().forEach(file -> names.add(file + ".example.json"));
    return names;
  }

  private static Set<String> fileNames(Path directory) {
    try (Stream<Path> files = Files.list(directory)) {
      return files.map(path -> path.getFileName().toString()).collect(Collectors.toSet());
    } catch (IOException e) {
      throw new UncheckedIOException(e);
    }
  }

  private static Path copy(Path source, Path target, String incompatible) {
    try {
      Files.createDirectories(target);
      try (Stream<Path> files = Files.list(source)) {
        for (Path file : files.toList()) {
          Files.copy(file, target.resolve(file.getFileName()));
        }
      }
      if ("sin-ejemplo".equals(incompatible)) {
        Files.delete(target.resolve("reserve-stock.v1.example.json"));
      } else {
        Files.writeString(
            target.resolve("stock-reserved.v1.example.json"), "{\"type\":\"StockReserved\"}");
      }
      return target;
    } catch (IOException e) {
      throw new UncheckedIOException(e);
    }
  }

  private static List<String> prefix(String file, List<Error> errors) {
    return errors.stream()
        .map(error -> file + ": " + error.getInstanceLocation() + " " + error.getMessage())
        .toList();
  }

  private static JsonNode read(Path path) {
    return JSON.readTree(path.toFile());
  }

  private static Map<String, String> contracts() {
    Map<String, String> contracts = new LinkedHashMap<>();
    contracts.put("ReserveStock", "reserve-stock.v1");
    contracts.put("ReleaseStock", "release-stock.v1");
    contracts.put("CapturePayment", "capture-payment.v1");
    contracts.put("RefundPayment", "refund-payment.v1");
    contracts.put("StockReserved", "stock-reserved.v1");
    contracts.put("StockRejected", "stock-rejected.v1");
    contracts.put("StockReleased", "stock-released.v1");
    contracts.put("PaymentCaptured", "payment-captured.v1");
    contracts.put("PaymentDeclined", "payment-declined.v1");
    contracts.put("PaymentUnavailable", "payment-unavailable.v1");
    contracts.put("PaymentRefunded", "payment-refunded.v1");
    contracts.put("InvoiceIssued", "invoice-issued.v1");
    return contracts;
  }
}
