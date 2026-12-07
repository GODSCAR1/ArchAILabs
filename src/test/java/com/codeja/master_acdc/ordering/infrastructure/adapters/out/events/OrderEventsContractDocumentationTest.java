package com.codeja.master_acdc.ordering.infrastructure.adapters.out.events;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Locale;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

class OrderEventsContractDocumentationTest {
  private static final Path EVENTS = Path.of("api", "events");
  private static final Path DOCUMENTATION = Path.of("docs", "events.md");
  private static final Path PRIVACY_ADR =
      Path.of("docs", "adr", "0019-datos-personales-en-eventos-de-pedidos.md");

  @Test
  @DisplayName("Decisión de privacidad documentada")
  void should_document_personal_data_decision_when_reviewing_contract_and_docs() {
    var placed = read(EVENTS.resolve("order-placed.v1.schema.json"));
    var personal = placed.path("properties").path("payload").path("properties");
    var events = readText(DOCUMENTATION);
    var adr = readText(PRIVACY_ADR);

    assertThat(personal.path("customerId").path("description").asText()).contains("Dato personal");
    assertThat(personal.path("customerName").path("description").asText())
        .contains("Dato personal");
    assertThat(events)
        .contains(
            "customerId",
            "customerName",
            "datos personales",
            "resumen y detalle",
            "ventas diarias no los usa",
            "0019-datos-personales-en-eventos-de-pedidos.md",
            "retention.ms=-1",
            "no permite borrar un mensaje concreto",
            "topic interno separado",
            "criptográfico",
            "no mapea `customerId` ni `customerName`");
    assertThat(adr.toLowerCase(Locale.ROOT))
        .contains(
            "retention.ms=-1",
            "no permite borrar un mensaje concreto",
            "solo los consumidores internos",
            "topic interno separado",
            "criptográfico",
            "no mapea `customerid` ni `customername`");
  }

  @Test
  @DisplayName("Correspondencia documentada sin prometer replay histórico completo")
  void should_document_projection_mapping_when_reviewing_contract_and_docs() {
    var events = readText(DOCUMENTATION);
    assertThat(events)
        .contains(
            "OrderPlaced",
            "OrderPaymentStarted",
            "OrderPaymentAbandoned",
            "OrderConfirmed",
            "OrderCancelled",
            "order-placed.v1.schema.json",
            "order-payment-started.v1.schema.json",
            "order-payment-abandoned.v1.schema.json",
            "order-confirmed.v1.schema.json",
            "order-cancelled.v1.schema.json",
            "order-refunded.v1.schema.json",
            "order-refunded.v1.example.json",
            "header.type",
            "header.orderId",
            "aggregateVersion",
            "occurredAt",
            "status",
            "snapshot",
            "fixedAmount",
            "importados",
            "OrderRefunded",
            "históricas incompletas",
            "reconstruir todo el histórico",
            "`message` nulo",
            "no están en el topic");
    assertThat(EVENTS.resolve("order-placed.v1.schema.json")).exists();
    assertThat(EVENTS.resolve("order-cancelled.v1.example.json")).exists();
  }

  @Test
  @DisplayName("Contrato de rechazo y su productor activo")
  void should_document_consumers_and_producer_when_rejection_contract_is_active() {
    var events = readText(DOCUMENTATION);
    assertThat(events)
        .contains(
            "OrderRejected",
            "order-rejected.v1.schema.json",
            "order-rejected.v1.example.json",
            "ocho tipos de esta versión",
            "Rechazo en las cuatro proyecciones",
            "`sagaId` y `reason` dentro de `payload`",
            "INSUFFICIENT_STOCK",
            "INVENTORY_TIMEOUT",
            "PAYMENT_TIMEOUT",
            "REJECTED",
            "Su productor está activo",
            "rechazo local desde PENDING",
            "motivo original",
            "Detalle conserva el motivo",
            "añade rejectionReason solo en REJECTED");
    assertThat(EVENTS.resolve("order-rejected.v1.schema.json")).exists();
    assertThat(EVENTS.resolve("order-rejected.v1.example.json")).exists();
  }

  private static String readText(Path path) {
    try {
      return Files.readString(path);
    } catch (IOException e) {
      throw new UncheckedIOException(e);
    }
  }

  private static tools.jackson.databind.JsonNode read(Path path) {
    return tools.jackson.databind.json.JsonMapper.builder().build().readTree(path.toFile());
  }
}
