package com.codeja.master_acdc.billing;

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
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Consumer;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.DeserializationFeature;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ObjectNode;

class BillingMessagingContractTest {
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
  private static final Map<String, String> PUBLISHED = published();

  @Test
  @DisplayName("Contratos de factura conservan correlación e importe")
  void should_validate_invoice_contracts_when_examples_and_schemas_are_current() {
    assertThat(contractFailures(EVENTS)).isEmpty();
    CONTRACTS.forEach(
        (type, file) -> {
          var schema = read(EVENTS.resolve(file + ".schema.json"));
          assertThat(schema.path("properties").path("type").path("const").asText()).isEqualTo(type);
          assertThat(schema.path("properties").path("version").path("const").asInt()).isEqualTo(1);
        });
    var command = example("IssueInvoice");
    var reply = example("InvoiceIssued");
    assertThat(command.has("orderId")).isTrue();
    assertThat(reply.has("orderId")).isFalse();
    assertThat(reply.has("aggregateVersion")).isFalse();
    assertThat(payload(command).has("total")).isTrue();
    assertThat(payload(command).path("currency").asText()).isEqualTo("COP");
    assertThat(payload(command).has("customerName")).isFalse();
    assertThat(payload(command).has("invoiceId")).isFalse();
    assertThat(payload(reply).path("invoiceId").asText()).isNotBlank();
    assertThat(payload(reply).path("issuedAt").asText()).isNotBlank();
    assertThat(payload(reply).has("total")).isFalse();
    assertThat(reply.has("rejection")).isFalse();
  }

  @Test
  @DisplayName("Contratos de factura conservan correlación e importe")
  void should_preserve_published_checkout_contracts_when_adding_invoice_contracts()
      throws Exception {
    for (var previous : PUBLISHED.entrySet()) {
      byte[] bytes =
          Files.readString(contractFile(previous.getKey()))
              .replace("\r\n", "\n")
              .getBytes(StandardCharsets.UTF_8);
      assertThat(HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes)))
          .as(previous.getKey())
          .isEqualTo(previous.getValue());
    }
    assertThat(CONTRACTS.keySet()).containsExactly("IssueInvoice", "InvoiceIssued");
    assertThat(PUBLISHED).hasSize(20);
  }

  @Test
  @DisplayName("Mensaje de factura inválido no produce efectos")
  void should_reject_invoice_envelope_when_required_field_is_invalid() {
    for (String field :
        List.of("eventId", "type", "version", "occurredAt", "sagaId", "orderId", "payload")) {
      assertRejected("IssueInvoice", event -> event.remove(field), field);
      assertRejected("IssueInvoice", event -> event.putNull(field), field);
    }
    for (String field : List.of("eventId", "sagaId", "orderId")) {
      assertRejected("IssueInvoice", event -> event.put(field, "no-es-un-uuid"), field);
    }
    assertRejected("IssueInvoice", event -> event.put("version", 2), "version");
    assertRejected("IssueInvoice", event -> event.put("version", 1.5), "version");
    assertRejected("IssueInvoice", event -> event.put("type", "InvoiceIssued"), "type");
    assertRejected(
        "IssueInvoice", event -> event.put("occurredAt", "2026-12-08 10:00"), "occurredAt");
    assertRejected("InvoiceIssued", event -> event.remove("sagaId"), "sagaId");
    assertRejected("InvoiceIssued", event -> payload(event).remove("invoiceId"), "invoiceId");
    assertRejected("InvoiceIssued", event -> payload(event).remove("issuedAt"), "issuedAt");
    assertRejected(
        "InvoiceIssued", event -> payload(event).put("invoiceId", "no-uuid"), "invoiceId");
  }

  @Test
  @DisplayName("Contratos de factura conservan correlación e importe")
  void should_keep_exact_amount_when_validating_invoice_boundaries() {
    for (String total : List.of("0", "25.30", "25.3000", "99999999999999999.99")) {
      var command = example("IssueInvoice");
      payload(command).put("total", new BigDecimal(total));
      assertThat(errors("IssueInvoice", command)).as(total).isEmpty();
      assertThat(payload(command).path("total").decimalValue())
          .as(total)
          .isEqualByComparingTo(total);
    }
  }

  @Test
  @DisplayName("Mensaje de factura inválido no produce efectos")
  void should_reject_amount_or_currency_when_outside_contract() {
    assertRejected("IssueInvoice", event -> payload(event).put("total", -1), "total");
    assertRejected(
        "IssueInvoice", event -> payload(event).put("total", new BigDecimal("25.301")), "total");
    assertRejected(
        "IssueInvoice",
        event -> payload(event).put("total", new BigDecimal("100000000000000000")),
        "total");
    assertRejected("IssueInvoice", event -> payload(event).put("total", "25.30"), "total");
    assertRejected("IssueInvoice", event -> payload(event).remove("total"), "total");
    assertRejected("IssueInvoice", event -> payload(event).put("currency", "eur"), "currency");
    assertRejected("IssueInvoice", event -> payload(event).put("currency", "EURO"), "currency");
    assertRejected("IssueInvoice", event -> payload(event).remove("currency"), "currency");
  }

  @Test
  @DisplayName("Contratos de factura conservan correlación e importe")
  void should_admit_additional_fields_when_invoice_contracts_evolve_additively() {
    for (String type : CONTRACTS.keySet()) {
      var event = example(type);
      event.put("traceId", "traza-1");
      payload(event).put("canal", "web");
      assertThat(errors(type, event)).as(type).isEmpty();
    }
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

  private static ObjectNode payload(ObjectNode event) {
    return (ObjectNode) event.path("payload");
  }

  private static ObjectNode example(String type) {
    return (ObjectNode) read(EVENTS.resolve(CONTRACTS.get(type) + ".example.json"));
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

  private static Set<String> expectedFiles() {
    Set<String> names = new LinkedHashSet<>();
    CONTRACTS.values().forEach(file -> names.add(file + ".schema.json"));
    CONTRACTS.values().forEach(file -> names.add(file + ".example.json"));
    return names;
  }

  private static Set<String> fileNames(Path directory) {
    try (var files = Files.list(directory)) {
      return files
          .map(path -> path.getFileName().toString())
          .collect(java.util.stream.Collectors.toSet());
    } catch (IOException e) {
      throw new UncheckedIOException(e);
    }
  }

  private static Path contractFile(String name) {
    Path base = EVENTS.toAbsolutePath().normalize();
    Path candidate = base.resolve(name).normalize();
    if (!candidate.startsWith(base)) {
      throw new IllegalArgumentException("Contract outside event directory");
    }
    return candidate;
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
    contracts.put("IssueInvoice", "issue-invoice.v1");
    contracts.put("InvoiceIssued", "invoice-issued.v1");
    return contracts;
  }

  private static Map<String, String> published() {
    Map<String, String> published = new LinkedHashMap<>(publishedCommands());
    published.putAll(publishedReplies());
    return published;
  }

  private static Map<String, String> publishedCommands() {
    Map<String, String> published = new LinkedHashMap<>();
    published.put(
        "reserve-stock.v1.schema.json",
        "0fecd54e9f262c8d7c063b23ef2231a97b8b576aa4496c5026dc670a6463facb");
    published.put(
        "reserve-stock.v1.example.json",
        "207b3122bb0dcb0f6623502fd5b86ddadce8b204e743dc7cce4b2985bdf96d28");
    published.put(
        "release-stock.v1.schema.json",
        "ac4df5c2e0546cfdfbac6c16081d3a3b86b5bcdaf857d2f9ea6b44cbbce57130");
    published.put(
        "release-stock.v1.example.json",
        "048cd09de04dfea9fb3beefe66b7fdd03afd9c54fc7f063a34c4d6587f9b1fc4");
    published.put(
        "capture-payment.v1.schema.json",
        "2053103bfee3dd6aecc04b874436a26f2c44270388e17dc55c24731328641b01");
    published.put(
        "capture-payment.v1.example.json",
        "3f46ecf58b54dc71c4e80e0c99404b65dcce460307da4ce0e4f98c7765d2a8bd");
    published.put(
        "refund-payment.v1.schema.json",
        "6337d90a868057db6c1677cbff615af337d63eb82695c6e8d054f2a2d00e4c99");
    published.put(
        "refund-payment.v1.example.json",
        "8837ed13ad530858146652d036a4e9d5a4df63038eac38a4bd3981ecba549c02");
    return published;
  }

  private static Map<String, String> publishedReplies() {
    Map<String, String> published = new LinkedHashMap<>();
    published.put(
        "stock-reserved.v1.schema.json",
        "d524d31710b2bfd71d203c729a0004e6a93d49b94d9d6e9bfb0441e0bd2086d3");
    published.put(
        "stock-reserved.v1.example.json",
        "766a9c5207f8e695fdba56eb056505cdadd561de48be71054a6e72dac97161ff");
    published.put(
        "stock-rejected.v1.schema.json",
        "d23d9248c2346b48564df7d925cac6a774fd2c401e5e97d9f656e926cecdda48");
    published.put(
        "stock-rejected.v1.example.json",
        "872e35af679b152fef549566f7996b2e7024079fcdadf954c204e2073e27f678");
    published.put(
        "stock-released.v1.schema.json",
        "f92da49a20de1b9dfaa6ed935d87cd9b7597e88ace645343d3d68f78a586a804");
    published.put(
        "stock-released.v1.example.json",
        "8f9d7208884c1ed459bd9b30c1747859363a5a1d9b617ec433c74081c8e38d97");
    published.put(
        "payment-captured.v1.schema.json",
        "2cc90c7b9521e364c25af8c1c1510591dfc5a406366186bffef7d91bf56f3103");
    published.put(
        "payment-captured.v1.example.json",
        "8bbbc155c52c63d8f7a87bf401499c270649c5c758c7055c63a08be00c2f63cc");
    published.put(
        "payment-declined.v1.schema.json",
        "979d3705ddc32e11cb8366dc0f425bbbaba4f0ea20f63a7dca8d5ba4bd734865");
    published.put(
        "payment-declined.v1.example.json",
        "4119b44e2437b1d5ce86f672d7aa923bc7305aeeec544abaa3e1380a97297fa0");
    published.put(
        "payment-refunded.v1.schema.json",
        "cf4bf483cad426758951426a40b412ca72ce18f2c16b5bb82c1d53e7f5865256");
    published.put(
        "payment-refunded.v1.example.json",
        "307aa1f2ff04f15a0f480bcc40ebcde657202692e2b1aa2bef67b18e6c5e3588");
    return published;
  }
}
