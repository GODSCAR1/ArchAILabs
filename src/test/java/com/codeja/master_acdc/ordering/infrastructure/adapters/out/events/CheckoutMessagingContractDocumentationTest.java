package com.codeja.master_acdc.ordering.infrastructure.adapters.out.events;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

class CheckoutMessagingContractDocumentationTest {
  private static final Path EVENTS = Path.of("api", "events");
  private static final Path DOCUMENTATION = Path.of("docs", "events.md");

  @Test
  @DisplayName("Documentación de checkout coincide con los contratos")
  void should_match_contract_tables_when_reviewing_checkout_documentation() {
    var docs = readText(DOCUMENTATION);
    var types = table(docs, "| Tipo | Base |");
    assertThat(types).hasSize(11);
    types.forEach(row -> assertTypeRow(row));
    assertFields(docs);
  }

  @Test
  @DisplayName("Topics tienen retención y responsables inequívocos")
  void should_define_topics_retention_and_owners_when_reviewing_documentation() {
    var docs = readText(DOCUMENTATION);
    var topics = table(docs, "| Topic | Tipos |");
    assertThat(topics.stream().map(row -> plain(row.get("Topic"))).toList())
        .containsExactly(
            "inventory.checkout-commands",
            "payments.checkout-commands",
            "billing.checkout-commands",
            "ordering.checkout-replies");
    for (Map<String, String> row : topics) {
      assertThat(row.get("Particiones")).isEqualTo("6");
      assertThat(row.get("Retención"))
          .contains("retention.ms=604800000", "retention.bytes=-1", "cleanup.policy=delete");
      assertThat(row.get("Grupo consumidor")).isNotBlank();
      assertThat(row.get("Declarante")).isNotBlank();
      assertThat(row.get("Productor")).isNotBlank();
    }
    assertThat(docs)
        .contains(
            "clave textual del UUID `sagaId`",
            "genera un comando nuevo por el outbox",
            "no se promete replay de checkout");
  }

  @Test
  @DisplayName("DLT y reintentos quedan definidos con el orquestador activo")
  void should_define_dlts_and_retries_when_reviewing_documentation() {
    var docs = readText(DOCUMENTATION);
    var dlts = table(docs, "| Topic origen | DLT |");
    assertThat(dlts).hasSize(4);
    dlts.forEach(
        row ->
            assertThat(plain(row.get("DLT"))).isEqualTo(plain(row.get("Topic origen")) + "-dlt"));
    assertThat(docs)
        .contains(
            "veneno sin reintentos",
            "infraestructura sin agotamiento",
            "tres reintentos",
            "`ordering.checkout-replies`",
            "`ordering.checkout-replies-dlt`",
            "`checkout-orchestrator`",
            "arranca en",
            "seis particiones y sin compactar");
  }

  @Test
  @DisplayName("Reserva cancelada tiene traducción contractual explícita")
  void should_document_cancelled_reservation_translation_when_reviewing_contract() {
    var docs = readText(DOCUMENTATION);
    var rejected = read(EVENTS.resolve("stock-rejected.v1.schema.json"));
    var reasons =
        rejected.path("properties").path("payload").path("properties").path("reason").path("enum");
    assertThat(values(reasons))
        .containsExactly("INSUFFICIENT_STOCK", "UNKNOWN_PRODUCT", "RESERVATION_CANCELLED");
    assertThat(docs)
        .contains(
            "`cancelledBeforeCreation`",
            "traduce al motivo interno `INVENTORY_TIMEOUT`",
            "timeout de inventario",
            "ignora la respuesta tardía",
            "`CheckoutReply.StockRejected(sagaId, INVENTORY_TIMEOUT)`");
  }

  private static void assertTypeRow(Map<String, String> row) {
    String type = plain(row.get("Tipo"));
    String base = plain(row.get("Base"));
    assertThat(Files.exists(EVENTS.resolve(base + ".schema.json"))).as(base).isTrue();
    assertThat(Files.exists(EVENTS.resolve(base + ".example.json"))).as(base).isTrue();
    var schema = read(EVENTS.resolve(base + ".schema.json"));
    assertThat(schema.path("properties").path("type").path("const").asText()).isEqualTo(type);
    assertThat(schema.path("properties").path("version").path("const").asInt()).isEqualTo(1);
    var required = values(schema.path("properties").path("payload").path("required"));
    assertThat(plain(row.get("Required del payload")))
        .isEqualTo(required.isEmpty() ? "ninguno" : String.join(", ", required));
  }

  private static void assertFields(String docs) {
    var fields = table(docs, "| Campo | Forma |");
    var reserve = read(EVENTS.resolve("reserve-stock.v1.schema.json"));
    var line = reserve.path("properties").path("payload").path("properties").path("lines");
    assertThat(fields.get(0).get("Forma"))
        .contains("productId", "quantity", "al menos un elemento");
    assertThat(fields.get(1).get("Forma")).contains("UUID");
    assertThat(fields.get(2).get("Forma"))
        .contains(
            number(line.path("items").path("properties").path("quantity").path("minimum")),
            number(line.path("items").path("properties").path("quantity").path("maximum")));
    assertThat(fields.get(3).get("Forma")).contains("multipleOf", "0.01", "99999999999999999.99");
    var capture = read(EVENTS.resolve("capture-payment.v1.schema.json"));
    assertThat(fields.get(4).get("Forma"))
        .contains(
            capture
                .path("properties")
                .path("payload")
                .path("properties")
                .path("currency")
                .path("pattern")
                .asText());
    assertThat(fields.get(5).get("Forma"))
        .contains("INSUFFICIENT_STOCK", "UNKNOWN_PRODUCT", "RESERVATION_CANCELLED");
  }

  private static List<Map<String, String>> table(String docs, String headerPrefix) {
    List<String> lines = docs.lines().toList();
    int start = -1;
    for (int i = 0; i < lines.size(); i++) {
      if (lines.get(i).startsWith(headerPrefix)) {
        start = i;
        break;
      }
    }
    assertThat(start).as("tabla %s", headerPrefix).isNotNegative();
    List<String> headers = cells(lines.get(start));
    List<Map<String, String>> rows = new ArrayList<>();
    for (int i = start + 1; i < lines.size(); i++) {
      String line = lines.get(i);
      if (!line.startsWith("|")) {
        break;
      }
      if (line.contains("---")) {
        continue;
      }
      List<String> values = cells(line);
      Map<String, String> row = new LinkedHashMap<>();
      for (int column = 0; column < headers.size(); column++) {
        row.put(headers.get(column), values.get(column));
      }
      rows.add(row);
    }
    return rows;
  }

  private static List<String> cells(String line) {
    String body = line.strip();
    if (body.startsWith("|")) {
      body = body.substring(1);
    }
    if (body.endsWith("|")) {
      body = body.substring(0, body.length() - 1);
    }
    return Arrays.stream(body.split("\\|", -1)).map(String::trim).toList();
  }

  private static String plain(String value) {
    return value.replace("`", "").trim();
  }

  private static String number(JsonNode node) {
    return node.decimalValue().toPlainString();
  }

  private static List<String> values(JsonNode array) {
    if (!array.isArray()) {
      return List.of();
    }
    return java.util.stream.StreamSupport.stream(array.spliterator(), false)
        .map(JsonNode::asText)
        .collect(Collectors.toList());
  }

  private static String readText(Path path) {
    try {
      return Files.readString(path);
    } catch (IOException e) {
      throw new UncheckedIOException(e);
    }
  }

  private static JsonNode read(Path path) {
    return JsonMapper.builder().build().readTree(path.toFile());
  }
}
