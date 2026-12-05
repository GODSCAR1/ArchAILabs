package com.codeja.master_acdc.ordering.infrastructure.adapters.out.events;

import static org.assertj.core.api.Assertions.assertThat;

import com.codeja.master_acdc.ordering.domain.event.OrderCancelled;
import com.codeja.master_acdc.ordering.domain.event.OrderConfirmed;
import com.codeja.master_acdc.ordering.domain.event.OrderEvent;
import com.codeja.master_acdc.ordering.domain.event.OrderPaymentAbandoned;
import com.codeja.master_acdc.ordering.domain.event.OrderPaymentStarted;
import com.codeja.master_acdc.ordering.domain.event.OrderPlaced;
import com.codeja.master_acdc.ordering.domain.event.OrderRefunded;
import com.codeja.master_acdc.ordering.domain.model.OrderCreation;
import com.codeja.master_acdc.ordering.domain.model.OrderLine;
import com.codeja.master_acdc.ordering.domain.model.OrderStatus;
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
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.function.Consumer;
import java.util.stream.Collectors;
import java.util.stream.Stream;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.kafka.support.serializer.JacksonJsonSerializer;
import tools.jackson.databind.DeserializationFeature;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ArrayNode;
import tools.jackson.databind.node.ObjectNode;

class OrderEventsContractTest {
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
  private static final List<String> STATUSES =
      List.of("PENDING", "PAYING", "PAID", "SHIPPED", "CANCELLED", "REFUNDED");

  @Test
  @DisplayName("Los seis tipos tienen contrato y ejemplo")
  void should_have_schema_and_example_when_inspecting_initial_contract() {
    assertThat(CONTRACTS.keySet())
        .containsExactly(
            "OrderPlaced",
            "OrderPaymentStarted",
            "OrderPaymentAbandoned",
            "OrderConfirmed",
            "OrderCancelled",
            "OrderRefunded");
    assertThat(contractFailures(EVENTS)).isEmpty();
    CONTRACTS.forEach(
        (type, file) -> {
          var schema = read(EVENTS.resolve(file + ".schema.json"));
          assertThat(schema.path("properties").path("type").path("const").asText()).isEqualTo(type);
          assertThat(schema.path("properties").path("version").path("const").asInt()).isEqualTo(1);
        });
    assertThat(CONTRACTS.keySet()).doesNotContain("OrderImported");
  }

  @Test
  @DisplayName("Versión contractual distinta de la versión del pedido")
  void should_admit_contract_version_and_aggregate_version_to_differ_when_validating() {
    var confirmation = confirmation();
    confirmation.put("version", 1);
    confirmation.put("aggregateVersion", 5);
    assertThat(errors("OrderConfirmed", confirmation)).isEmpty();
  }

  @ParameterizedTest
  @ValueSource(strings = {"eventId", "orderId", "occurredAt", "version", "type", "payload"})
  @DisplayName("Sobre incompleto o incompatible se rechaza")
  void should_reject_envelope_when_required_field_is_missing(String field) {
    var placed = placed();
    ((ObjectNode) placed).remove(field);
    assertThat(errors("OrderPlaced", placed)).isNotEmpty().anyMatch(error -> error.contains(field));
  }

  @ParameterizedTest
  @ValueSource(strings = {"eventId", "orderId"})
  @DisplayName("Sobre incompleto o incompatible se rechaza")
  void should_reject_envelope_when_uuid_is_invalid(String field) {
    var placed = placed();
    placed.put(field, "no-es-un-uuid");
    assertThat(errors("OrderPlaced", placed)).isNotEmpty().anyMatch(error -> error.contains(field));
  }

  @Test
  @DisplayName("Sobre incompleto o incompatible se rechaza")
  void should_reject_envelope_when_date_type_version_or_aggregate_version_is_invalid() {
    var invalidDate = placed();
    invalidDate.put("occurredAt", "2026-12-03 10:15");
    assertThat(errors("OrderPlaced", invalidDate)).anyMatch(e -> e.contains("occurredAt"));

    var wrongVersion = placed();
    wrongVersion.put("version", 99);
    assertThat(errors("OrderPlaced", wrongVersion)).anyMatch(e -> e.contains("version"));

    var wrongType = placed();
    wrongType.put("type", "OrderCancelled");
    assertThat(errors("OrderPlaced", wrongType)).anyMatch(e -> e.contains("type"));

    var zeroVersion = placed();
    zeroVersion.put("aggregateVersion", 0);
    assertThat(errors("OrderPlaced", zeroVersion)).anyMatch(e -> e.contains("aggregateVersion"));

    var fractionalVersion = placed();
    fractionalVersion.put("aggregateVersion", 1.5);
    assertThat(errors("OrderPlaced", fractionalVersion))
        .anyMatch(e -> e.contains("aggregateVersion"));
  }

  @Test
  @DisplayName("Creación conserva los datos capturados")
  void should_preserve_captured_snapshot_when_validating_creation_example() {
    var placed = placed();
    var payload = placed.path("payload");
    assertThat(errors("OrderPlaced", placed)).isEmpty();
    assertThat(payload.path("customerId").asText()).isNotBlank();
    assertThat(payload.path("customerName").asText()).isEqualTo("Cliente Ejemplo");
    assertThat(Instant.parse(payload.path("placedAt").asText()))
        .isEqualTo(Instant.parse(placed.path("occurredAt").asText()));
    assertThat(payload.path("lines")).isNotEmpty();
    assertThat(payload.path("lines"))
        .allSatisfy(
            line -> {
              assertThat(line.path("productId").asText()).isNotBlank();
              assertThat(line.has("sku")).isFalse();
            });
    List<String> productIds = new ArrayList<>();
    payload.path("lines").forEach(line -> productIds.add(line.path("productId").asText()));
    assertThat(productIds).doesNotHaveDuplicates();
  }

  @Test
  @DisplayName("Nombres ausentes siguen siendo válidos")
  void should_accept_explicit_null_names_when_creation_names_are_absent() {
    var placed = placed();
    var payload = (ObjectNode) placed.path("payload");
    payload.putNull("customerName");
    ((ObjectNode) ((ArrayNode) payload.path("lines")).get(0)).putNull("productName");
    assertThat(errors("OrderPlaced", placed)).isEmpty();
    assertThat(payload.path("customerName").isNull()).isTrue();
    assertThat(payload.path("lines").get(0).path("productName").isNull()).isTrue();
  }

  @Test
  @DisplayName("Estados de origen independientes de la transición")
  void should_admit_every_known_origin_when_validating_each_transition() {
    for (String type :
        List.of(
            "OrderPaymentStarted",
            "OrderPaymentAbandoned",
            "OrderConfirmed",
            "OrderCancelled",
            "OrderRefunded")) {
      for (String status : STATUSES) {
        var event = example(type);
        ((ObjectNode) event.path("payload")).put("fromStatus", status);
        event.put("aggregateVersion", 2);
        assertThat(errors(type, event)).as("%s desde %s", type, status).isEmpty();
      }
    }
  }

  @Test
  @DisplayName("Forma de transición incompatible se rechaza")
  void should_reject_transition_when_origin_destination_or_version_is_incompatible() {
    assertRejected(
        "OrderPaymentStarted", event -> payload(event).put("fromStatus", "UNKNOWN"), "fromStatus");
    assertRejected(
        "OrderPaymentStarted", event -> payload(event).put("toStatus", "PAID"), "toStatus");
    assertRejected(
        "OrderConfirmed", event -> payload(event).put("toStatus", "SHIPPED"), "toStatus");
    assertRejected("OrderCancelled", event -> payload(event).put("toStatus", "PAID"), "toStatus");
    assertRejected("OrderRefunded", event -> payload(event).put("toStatus", "PAID"), "toStatus");
    assertRejected("OrderCancelled", event -> event.put("aggregateVersion", 1), "aggregateVersion");
    assertRejected("OrderCancelled", event -> event.put("aggregateVersion", 0), "aggregateVersion");
    assertRejected(
        "OrderCancelled", event -> event.put("aggregateVersion", 1.5), "aggregateVersion");
    assertRejected("OrderRefunded", event -> event.put("aggregateVersion", 0), "aggregateVersion");
    assertRejected("OrderRefunded", event -> event.put("aggregateVersion", 1), "aggregateVersion");
    assertRejected(
        "OrderRefunded", event -> event.put("aggregateVersion", 1.5), "aggregateVersion");
  }

  @Test
  @DisplayName("Confirmación conserva líneas e importe exacto")
  void should_preserve_lines_and_exact_amount_when_validating_confirmation_example() {
    var confirmation = confirmation();
    var payload = confirmation.path("payload");
    assertThat(errors("OrderConfirmed", confirmation)).isEmpty();
    assertThat(payload.path("lines").get(0).path("quantity").asInt()).isEqualTo(2);
    assertThat(payload.path("fixedAmount").decimalValue()).isEqualByComparingTo("25.30");
    payload(confirmation).put("fixedAmount", 0);
    assertThat(errors("OrderConfirmed", confirmation)).isEmpty();
  }

  @Test
  @DisplayName("Líneas o importe inválidos se rechazan")
  void should_reject_confirmation_when_lines_or_amount_are_invalid() {
    assertRejected("OrderConfirmed", event -> payload(event).remove("fixedAmount"), "fixedAmount");
    assertRejected(
        "OrderConfirmed", event -> ((ArrayNode) payload(event).path("lines")).removeAll(), "lines");
    assertRejected("OrderConfirmed", event -> quantity(event, 0), "quantity");
    assertRejected("OrderConfirmed", event -> quantity(event, 1.5), "quantity");
    assertRejected("OrderConfirmed", event -> payload(event).put("fixedAmount", -1), "fixedAmount");
    assertRejected(
        "OrderConfirmed", event -> payload(event).put("fixedAmount", "25.30"), "fixedAmount");
    assertRejected(
        "OrderConfirmed",
        event -> payload(event).put("fixedAmount", 100000000000000000L),
        "fixedAmount");
    assertRejected(
        "OrderConfirmed", event -> payload(event).put("fixedAmount", 25.301), "fixedAmount");
  }

  @Test
  @DisplayName("Reembolso conserva estado previo y líneas")
  void should_preserve_previous_status_and_lines_when_validating_refund_example() {
    var refund = example("OrderRefunded");
    var payload = refund.path("payload");
    assertThat(errors("OrderRefunded", refund)).isEmpty();
    assertThat(payload.path("toStatus").asText()).isEqualTo("REFUNDED");
    assertThat(payload.path("fromStatus").asText()).isIn("PAID", "SHIPPED");
    assertThat(payload.path("lines").get(0).path("quantity").asInt()).isPositive();
    assertThat(payload.has("fixedAmount")).isFalse();
    assertThat(payload.has("customerId")).isFalse();
    assertThat(payload.has("customerName")).isFalse();
  }

  @Test
  @DisplayName("Reembolso sin líneas o con cantidad inválida se rechaza")
  void should_reject_refund_when_lines_or_quantity_are_invalid() {
    assertRejected("OrderRefunded", event -> payload(event).remove("lines"), "lines");
    assertRejected(
        "OrderRefunded", event -> ((ArrayNode) payload(event).path("lines")).removeAll(), "lines");
    assertRejected("OrderRefunded", event -> quantity(event, 0), "quantity");
    assertRejected("OrderRefunded", event -> quantity(event, 1.5), "quantity");
  }

  @Test
  @DisplayName("Todos los ejemplos validan sin infraestructura")
  void should_validate_all_examples_without_infrastructure_when_running_producer_check(
      @TempDir Path temporary) {
    assertThat(contractFailures(EVENTS)).isEmpty();
    assertThat(
            contractFailures(
                copy(EVENTS, temporary.resolve("missing"), "order-confirmed.v1.example.json")))
        .isNotEmpty();
    assertThat(
            contractFailures(
                copy(EVENTS, temporary.resolve("broken"), "order-placed.v1.example.json")))
        .isNotEmpty();
  }

  @Test
  @DisplayName("Campos adicionales compatibles")
  void should_accept_unknown_fields_when_evolving_additively() {
    var confirmation = confirmation();
    confirmation.put("traceId", "traza-1");
    payload(confirmation).put("canal", "web");
    ((ObjectNode) ((ArrayNode) payload(confirmation).path("lines")).get(0)).put("unidad", "ud");
    assertThat(errors("OrderConfirmed", confirmation)).isEmpty();
  }

  @Test
  @DisplayName("Eventos reales serializados validan contra los esquemas")
  void should_validate_every_real_event_when_serialized_by_the_producer() {
    try (var serializer = new JacksonJsonSerializer<JsonNode>()) {
      serializer.setAddTypeInfo(false);
      for (var entry : realEvents()) {
        var message = OrderIntegrationEventMapper.message(entry.getValue(), UUID.randomUUID());
        assertThat(message).isNotNull();
        var decoded = JSON.readTree(serializer.serialize("ordering.order-events", message));
        assertThat(errors(entry.getKey(), decoded)).as(entry.getKey()).isEmpty();
      }
    }
    assertThat(contractFailures(EVENTS)).isEmpty();
  }

  private static List<Map.Entry<String, OrderEvent>> realEvents() {
    UUID order = UUID.randomUUID();
    UUID customer = UUID.randomUUID();
    UUID product = UUID.randomUUID();
    List<OrderLine> lines = List.of(new OrderLine(product, 2));
    Instant now = Instant.parse("2026-12-03T10:00:00Z");
    return List.of(
        Map.entry(
            "OrderPlaced",
            new OrderPlaced(
                order,
                customer,
                1,
                new OrderCreation("Cliente", Map.of(product, "Producto"), now),
                lines)),
        Map.entry("OrderPaymentStarted", new OrderPaymentStarted(order, 2, now)),
        Map.entry("OrderPaymentAbandoned", new OrderPaymentAbandoned(order, 3, now)),
        Map.entry(
            "OrderConfirmed", new OrderConfirmed(order, lines, 4, now, new BigDecimal("25.30"))),
        Map.entry("OrderCancelled", new OrderCancelled(order, lines, 5, now, OrderStatus.PAID)),
        Map.entry("OrderRefunded", new OrderRefunded(order, lines, 6, now, OrderStatus.PAID)));
  }

  static List<String> contractFailures(Path directory) {
    List<String> failures = new ArrayList<>();
    Set<String> expected = expectedFiles();
    Set<String> present = fileNames(directory);
    expected.stream()
        .filter(name -> !present.contains(name))
        .forEach(name -> failures.add("Falta " + name));
    present.stream()
        .filter(name -> name.startsWith("order-"))
        .filter(name -> !expected.contains(name))
        .forEach(name -> failures.add("Huérfano " + name));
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

  private static List<String> errors(String type, JsonNode event) {
    Path schemaPath = EVENTS.resolve(CONTRACTS.get(type) + ".schema.json");
    return REGISTRY.getSchema(read(schemaPath)).validate(event).stream()
        .map(error -> error.getInstanceLocation() + " " + error.getMessage())
        .toList();
  }

  private static void assertRejected(String type, Consumer<ObjectNode> mutation, String field) {
    ObjectNode event = example(type);
    mutation.accept(event);
    assertThat(errors(type, event)).as(type).isNotEmpty().anyMatch(error -> error.contains(field));
  }

  private static void quantity(ObjectNode event, Number quantity) {
    var line = (ObjectNode) ((ArrayNode) payload(event).path("lines")).get(0);
    if (quantity instanceof Integer value) {
      line.put("quantity", value);
    } else {
      line.put("quantity", quantity.doubleValue());
    }
  }

  private static ObjectNode payload(ObjectNode event) {
    return (ObjectNode) event.path("payload");
  }

  private static ObjectNode example(String type) {
    return (ObjectNode) read(EVENTS.resolve(CONTRACTS.get(type) + ".example.json"));
  }

  private static ObjectNode placed() {
    return example("OrderPlaced");
  }

  private static ObjectNode confirmation() {
    return example("OrderConfirmed");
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
      if ("order-confirmed.v1.example.json".equals(incompatible)) {
        Files.delete(target.resolve(incompatible));
      } else {
        Files.writeString(target.resolve(incompatible), "{\"type\":\"OrderPlaced\"}");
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
    contracts.put("OrderPlaced", "order-placed.v1");
    contracts.put("OrderPaymentStarted", "order-payment-started.v1");
    contracts.put("OrderPaymentAbandoned", "order-payment-abandoned.v1");
    contracts.put("OrderConfirmed", "order-confirmed.v1");
    contracts.put("OrderCancelled", "order-cancelled.v1");
    contracts.put("OrderRefunded", "order-refunded.v1");
    return contracts;
  }
}
