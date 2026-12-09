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
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Consumer;
import java.util.stream.Collectors;
import java.util.stream.Stream;
import tools.jackson.databind.DeserializationFeature;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ArrayNode;
import tools.jackson.databind.node.ObjectNode;

/** Contratos de Pedidos y utilidades comunes de sus pruebas contractuales. */
abstract class OrderEventsContractSupport {
  static final JsonMapper JSON =
      JsonMapper.builder().enable(DeserializationFeature.USE_BIG_DECIMAL_FOR_FLOATS).build();
  static final Path EVENTS = Path.of("api", "events");
  static final SchemaRegistry REGISTRY =
      SchemaRegistry.withDefaultDialect(
          SpecificationVersion.DRAFT_2020_12,
          builder ->
              builder
                  .nodeReader(nodeReader -> nodeReader.jsonMapper(JSON))
                  .schemaRegistryConfig(
                      SchemaRegistryConfig.builder().formatAssertionsEnabled(true).build()));
  static final Schema METASCHEMA =
      REGISTRY.getSchema(SchemaLocation.of("https://json-schema.org/draft/2020-12/schema"));
  static final Map<String, String> CONTRACTS = contracts();
  static final Map.Entry<String, String> REJECTED = Map.entry("OrderRejected", "order-rejected.v1");
  static final Map<String, String> ALL_CONTRACTS = allContracts();
  static final List<String> STATUSES =
      List.of("PENDING", "PAYING", "PAID", "SHIPPED", "CANCELLED", "REFUNDED");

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
    ALL_CONTRACTS.forEach(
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

  static List<String> errors(String type, JsonNode event) {
    Path schemaPath = EVENTS.resolve(ALL_CONTRACTS.get(type) + ".schema.json");
    return REGISTRY.getSchema(read(schemaPath)).validate(event).stream()
        .map(error -> error.getInstanceLocation() + " " + error.getMessage())
        .toList();
  }

  static List<String> errorsV2(JsonNode event) {
    Path schemaPath = EVENTS.resolve("order-checkout-progressed.v2.schema.json");
    return REGISTRY.getSchema(read(schemaPath)).validate(event).stream()
        .map(error -> error.getInstanceLocation() + " " + error.getMessage())
        .toList();
  }

  static void assertRejected(String type, Consumer<ObjectNode> mutation, String field) {
    ObjectNode event = example(type);
    mutation.accept(event);
    assertThat(errors(type, event)).as(type).isNotEmpty().anyMatch(error -> error.contains(field));
  }

  static void quantity(ObjectNode event, Number quantity) {
    var line = (ObjectNode) ((ArrayNode) payload(event).path("lines")).get(0);
    if (quantity instanceof Integer value) {
      line.put("quantity", value);
    } else {
      line.put("quantity", quantity.doubleValue());
    }
  }

  static List<String> productIds(ObjectNode event) {
    List<String> productIds = new ArrayList<>();
    payload(event).path("lines").forEach(line -> productIds.add(line.path("productId").asText()));
    return productIds;
  }

  static ObjectNode payload(ObjectNode event) {
    return (ObjectNode) event.path("payload");
  }

  static ObjectNode example(String type) {
    return (ObjectNode) read(EVENTS.resolve(ALL_CONTRACTS.get(type) + ".example.json"));
  }

  static ObjectNode placed() {
    return example("OrderPlaced");
  }

  static ObjectNode confirmation() {
    return example("OrderConfirmed");
  }

  static Set<String> expectedFiles() {
    Set<String> names = new LinkedHashSet<>();
    ALL_CONTRACTS.values().forEach(file -> names.add(file + ".schema.json"));
    ALL_CONTRACTS.values().forEach(file -> names.add(file + ".example.json"));
    names.add("order-checkout-progressed.v2.schema.json");
    names.add("order-checkout-progressed.v2.example.json");
    return names;
  }

  static Set<String> fileNames(Path directory) {
    try (Stream<Path> files = Files.list(directory)) {
      return files.map(path -> path.getFileName().toString()).collect(Collectors.toSet());
    } catch (IOException e) {
      throw new UncheckedIOException(e);
    }
  }

  static Path copy(Path source, Path target, String incompatible) {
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

  static List<String> prefix(String file, List<Error> errors) {
    return errors.stream()
        .map(error -> file + ": " + error.getInstanceLocation() + " " + error.getMessage())
        .toList();
  }

  static JsonNode read(Path path) {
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
    contracts.put("OrderRejected", "order-rejected.v1");
    return contracts;
  }

  private static Map<String, String> allContracts() {
    Map<String, String> contracts = new LinkedHashMap<>(contracts());
    contracts.put(REJECTED.getKey(), REJECTED.getValue());
    contracts.put("OrderCheckoutProgressed", "order-checkout-progressed.v1");
    return contracts;
  }
}
