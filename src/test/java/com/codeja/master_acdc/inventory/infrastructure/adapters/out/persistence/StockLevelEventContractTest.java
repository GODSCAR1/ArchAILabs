package com.codeja.master_acdc.inventory.infrastructure.adapters.out.persistence;

import static org.assertj.core.api.Assertions.assertThat;

import com.networknt.schema.Schema;
import com.networknt.schema.SchemaLocation;
import com.networknt.schema.SchemaRegistry;
import com.networknt.schema.SchemaRegistryConfig;
import com.networknt.schema.SpecificationVersion;
import java.nio.file.Path;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.DeserializationFeature;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ObjectNode;

class StockLevelEventContractTest {
  private static final JsonMapper JSON =
      JsonMapper.builder().enable(DeserializationFeature.USE_BIG_DECIMAL_FOR_FLOATS).build();
  private static final Path EVENTS = Path.of("api", "events");
  private static final String SCHEMA = "stock-level-changed.v1.schema.json";
  private static final String EXAMPLE = "stock-level-changed.v1.example.json";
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
  private static final Schema STOCK = REGISTRY.getSchema(read(EVENTS.resolve(SCHEMA)));
  private static final UUID PRODUCT = UUID.fromString("653cb92f-2a85-4c70-bef0-d0662d38c99a");

  @Test
  @DisplayName("Saldo publicado cumple el contrato")
  void should_publish_valid_message_when_available_is_positive_or_zero() {
    for (int available : List.of(0, 12)) {
      String message =
          StockEventMessageMapper.toMessage(
              UUID.randomUUID(), PRODUCT, available, 7L, Instant.parse("2026-12-03T10:15:30Z"));
      JsonNode node = JSON.readTree(message);

      assertThat(STOCK.validate(node)).isEmpty();
      assertThat(node.path("type").asText()).isEqualTo("StockLevelChanged");
      assertThat(node.path("version").asInt()).isEqualTo(1);
      assertThat(node.path("productId").asText()).isEqualTo(PRODUCT.toString());
      assertThat(node.path("stockVersion").asLong()).isEqualTo(7);
      assertThat(node.path("payload").path("available").asInt()).isEqualTo(available);
    }
  }

  @Test
  void should_validate_schema_and_example_when_inspecting_contract() {
    JsonNode schema = read(EVENTS.resolve(SCHEMA));
    JsonNode example = read(EVENTS.resolve(EXAMPLE));

    assertThat(METASCHEMA.validate(schema)).isEmpty();
    assertThat(STOCK.validate(example)).isEmpty();
  }

  @Test
  void should_reject_when_required_field_version_or_range_is_invalid() {
    ObjectNode valid = (ObjectNode) JSON.readTree(positive()).deepCopy();
    assertThat(STOCK.validate(valid)).isEmpty();

    ObjectNode missing = valid.deepCopy();
    missing.remove("productId");
    assertThat(STOCK.validate(missing)).isNotEmpty();

    ObjectNode wrongVersion = valid.deepCopy();
    wrongVersion.put("version", 2);
    assertThat(STOCK.validate(wrongVersion)).isNotEmpty();

    ObjectNode zeroStockVersion = valid.deepCopy();
    zeroStockVersion.put("stockVersion", 0);
    assertThat(STOCK.validate(zeroStockVersion)).isNotEmpty();

    ObjectNode negativeAvailable = valid.deepCopy();
    ((ObjectNode) negativeAvailable.path("payload")).put("available", -1);
    assertThat(STOCK.validate(negativeAvailable)).isNotEmpty();
  }

  private static String positive() {
    return StockEventMessageMapper.toMessage(
        UUID.randomUUID(), PRODUCT, 12, 1L, Instant.parse("2026-12-03T10:15:30Z"));
  }

  private static JsonNode read(Path path) {
    return JSON.readTree(path.toFile());
  }
}
