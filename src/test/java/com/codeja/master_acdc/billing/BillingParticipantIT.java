package com.codeja.master_acdc.billing;

import static org.assertj.core.api.Assertions.assertThat;

import com.codeja.master_acdc.IntegrationTest;
import com.codeja.master_acdc.billing.application.port.IssueInvoiceCommand;
import com.codeja.master_acdc.billing.application.port.IssueInvoiceUseCase;
import com.codeja.master_acdc.billing.infrastructure.adapters.out.messaging.BillingCheckoutKafkaRelay;
import com.networknt.schema.SchemaRegistry;
import com.networknt.schema.SpecificationVersion;
import java.math.BigDecimal;
import java.nio.file.Path;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.mockito.Mockito;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.JdbcTemplate;
import org.testcontainers.kafka.KafkaContainer;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

class BillingParticipantIT extends IntegrationTest {
  private static final Instant AT = Instant.parse("2026-12-08T10:00:01Z");
  private static final JsonMapper JSON = JsonMapper.builder().build();
  private static final SchemaRegistry SCHEMAS =
      SchemaRegistry.withDefaultDialect(
          SpecificationVersion.DRAFT_2020_12,
          builder -> builder.nodeReader(reader -> reader.jsonMapper(JSON)));

  @Autowired private BillingCheckoutKafkaRelay relay;
  @Autowired private IssueInvoiceUseCase issueInvoice;
  @Autowired private KafkaContainer kafka;
  @Autowired private JdbcTemplate jdbc;

  @Test
  @DisplayName("Emisión conserva los datos fijados")
  void should_issue_invoice_and_reply_when_command_is_valid() {
    Mockito.doReturn(AT).when(spiedClock).instant();
    UUID sagaId = UUID.randomUUID();
    UUID orderId = UUID.randomUUID();

    kafka().send(sagaId.toString(), command(UUID.randomUUID(), sagaId, orderId, "25.30"));
    awaitProjectionConsumers();
    relay.publishPending();
    awaitProjectionConsumers();

    assertThat(invoices(sagaId)).isEqualTo(1);
    String message = kafka().replies(sagaId, 1).getFirst();
    assertReply(message, sagaId, AT);
    assertThat(issuedAt(sagaId)).isEqualTo(AT);
  }

  @Test
  @DisplayName("Duplicados conservan factura y fecha originales")
  void should_keep_original_date_when_command_repeats_with_distinct_event_id() {
    Mockito.doReturn(AT).when(spiedClock).instant();
    UUID sagaId = UUID.randomUUID();
    UUID orderId = UUID.randomUUID();

    kafka().send(sagaId.toString(), command(UUID.randomUUID(), sagaId, orderId, "25.3000"));
    awaitProjectionConsumers();
    kafka().send(sagaId.toString(), command(UUID.randomUUID(), sagaId, orderId, "25.30"));
    awaitProjectionConsumers();
    relay.publishPending();
    awaitProjectionConsumers();

    List<String> replies = kafka().replies(sagaId, 2);
    assertThat(invoices(sagaId)).isEqualTo(1);
    assertThat(replies)
        .extracting(message -> BillingCheckoutKafka.field(message, "eventId"))
        .doesNotHaveDuplicates();
    assertThat(replies)
        .extracting(message -> BillingCheckoutKafka.field(message, "payload", "issuedAt"))
        .containsOnly(AT.toString());
  }

  @Test
  @DisplayName("Reutilización incompatible se conserva como anomalía")
  void should_send_conflict_to_dlt_when_saga_is_reused_with_other_data() {
    Mockito.doReturn(AT).when(spiedClock).instant();
    UUID sagaId = UUID.randomUUID();
    UUID orderId = UUID.randomUUID();
    issueInvoice.issue(new IssueInvoiceCommand(sagaId, orderId, new BigDecimal("25.30"), "COP"));
    String originalEventId = eventId(sagaId);

    kafka().send(sagaId.toString(), command(UUID.randomUUID(), sagaId, orderId, "99.99"));
    awaitProjectionConsumers();
    relay.publishPending();

    assertThat(kafka().deadLetters(sagaId, 1)).hasSize(1);
    assertThat(invoices(sagaId)).isEqualTo(1);
    assertThat(issuedAt(sagaId)).isEqualTo(AT);
    assertThat(replies(sagaId)).isEqualTo(1);
    String reply = kafka().replies(sagaId, 1).getFirst();
    assertThat(BillingCheckoutKafka.field(reply, "eventId")).isEqualTo(originalEventId);
  }

  @Test
  @DisplayName("Mensaje de factura inválido no produce efectos")
  void should_send_invalid_command_to_dlt_when_payload_is_invalid() {
    UUID sagaId = UUID.randomUUID();
    UUID orderId = UUID.randomUUID();

    kafka().send(sagaId.toString(), command(UUID.randomUUID(), sagaId, orderId, "25.301"));
    awaitProjectionConsumers();

    assertThat(kafka().deadLetters(sagaId, 1)).hasSize(1);
    assertThat(invoices(sagaId)).isZero();
    assertThat(replies(sagaId)).isZero();
  }

  private void assertReply(String message, UUID sagaId, Instant issuedAt) {
    JsonNode envelope = JSON.readTree(message);
    assertThat(envelope.path("type").asText()).isEqualTo("InvoiceIssued");
    assertThat(envelope.path("version").asInt()).isEqualTo(1);
    assertThat(envelope.path("sagaId").asText()).isEqualTo(sagaId.toString());
    assertThat(envelope.has("orderId")).isFalse();
    assertThat(envelope.path("payload").path("invoiceId").asText()).isEqualTo(sagaId.toString());
    assertThat(envelope.path("payload").path("issuedAt").asText()).isEqualTo(issuedAt.toString());
    assertThat(schemaErrors(envelope)).isEmpty();
  }

  private static List<String> schemaErrors(JsonNode envelope) {
    return SCHEMAS
        .getSchema(
            JSON.readTree(Path.of("api", "events", "invoice-issued.v1.schema.json").toFile()))
        .validate(envelope)
        .stream()
        .map(error -> error.getInstanceLocation() + " " + error.getMessage())
        .toList();
  }

  private static String command(UUID eventId, UUID sagaId, UUID orderId, String total) {
    return BillingCheckoutKafka.issueInvoice(eventId, sagaId, orderId, total, "COP");
  }

  private BillingCheckoutKafka kafka() {
    return new BillingCheckoutKafka(kafka.getBootstrapServers());
  }

  private int invoices(UUID sagaId) {
    return jdbc.queryForObject(
        "select count(*) from billing_invoice where saga_id = ?", Integer.class, sagaId);
  }

  private int replies(UUID sagaId) {
    return jdbc.queryForObject(
        "select count(*) from billing_checkout_outbox where saga_id = ?", Integer.class, sagaId);
  }

  private String eventId(UUID sagaId) {
    return jdbc.queryForObject(
        "select message ->> 'eventId' from billing_checkout_outbox where saga_id = ?",
        String.class,
        sagaId);
  }

  private Instant issuedAt(UUID sagaId) {
    return jdbc.queryForObject(
            "select issued_at from billing_invoice where saga_id = ?",
            java.time.OffsetDateTime.class,
            sagaId)
        .toInstant();
  }
}
