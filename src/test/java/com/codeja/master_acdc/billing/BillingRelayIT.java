package com.codeja.master_acdc.billing;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.codeja.master_acdc.IntegrationTest;
import com.codeja.master_acdc.billing.application.port.IssueInvoiceCommand;
import com.codeja.master_acdc.billing.application.port.IssueInvoiceUseCase;
import com.codeja.master_acdc.billing.infrastructure.adapters.out.messaging.BillingCheckoutKafkaRelay;
import com.codeja.master_acdc.billing.infrastructure.tracing.TraceContext;
import java.math.BigDecimal;
import java.time.Instant;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import javax.sql.DataSource;
import org.apache.kafka.clients.producer.ProducerConfig;
import org.apache.kafka.common.serialization.StringSerializer;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.mockito.Mockito;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.kafka.core.DefaultKafkaProducerFactory;
import org.springframework.kafka.core.ProducerFactory;
import org.springframework.kafka.support.serializer.JacksonJsonSerializer;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import org.testcontainers.kafka.KafkaContainer;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

class BillingRelayIT extends IntegrationTest {
  private static final Instant AT = Instant.parse("2026-12-08T10:00:01Z");
  private static final JsonMapper JSON = JsonMapper.builder().build();

  @Autowired private BillingCheckoutKafkaRelay relay;
  @Autowired private IssueInvoiceUseCase issueInvoice;
  @Autowired private KafkaContainer kafka;
  @Autowired private JdbcTemplate jdbc;
  @Autowired private DataSource dataSource;
  @Autowired private PlatformTransactionManager manager;

  @Test
  @DisplayName("Respuesta pendiente sobrevive al reinicio")
  void should_keep_reply_pending_when_broker_is_unavailable() {
    UUID sagaId = UUID.randomUUID();
    UUID eventId = UUID.randomUUID();
    insertPending(sagaId, eventId);

    BillingCheckoutKafkaRelay unreachable =
        new BillingCheckoutKafkaRelay(
            jdbc,
            new TransactionTemplate(manager),
            producerFactory("localhost:1"),
            BillingCheckoutKafka.REPLIES,
            TraceContext.noop());
    assertThatThrownBy(unreachable::publishPending).isInstanceOf(RuntimeException.class);
    assertThat(published(sagaId)).isFalse();

    relay.publishPending();

    String message = kafka().replies(sagaId, 1).getFirst();
    assertThat(published(sagaId)).isTrue();
    assertThat(JSON.readTree(message).path("eventId").asText()).isEqualTo(eventId.toString());
  }

  @Test
  @DisplayName("Relays concurrentes mantienen el orden de respuestas")
  void should_not_publish_later_reply_when_earlier_reply_is_locked() throws Exception {
    UUID sagaId = UUID.randomUUID();
    UUID firstEvent = UUID.randomUUID();
    UUID secondEvent = UUID.randomUUID();
    insertPending(sagaId, firstEvent);
    insertPending(sagaId, secondEvent);

    try (var connection = dataSource.getConnection()) {
      connection.setAutoCommit(false);
      try (var statement =
          connection.prepareStatement(
              """
              select id from billing_checkout_outbox
              where saga_id = ? order by id for update
              """)) {
        statement.setObject(1, sagaId);
        boolean found = statement.executeQuery().next();
        assertThat(found).isTrue();
      }

      relay.publishPending();
      assertThat(unpublished(sagaId)).isEqualTo(2);
      connection.rollback();
    }

    relay.publishPending();
    relay.publishPending();

    List<String> messages = kafka().replies(sagaId, 2);
    assertThat(messages)
        .extracting(message -> BillingCheckoutKafka.field(message, "eventId"))
        .containsExactly(firstEvent.toString(), secondEvent.toString());
  }

  @Test
  @DisplayName("Republicar una respuesta conserva el mensaje y no repite la factura")
  void should_keep_message_when_relay_runs_again() {
    Mockito.doReturn(AT).when(spiedClock).instant();
    UUID sagaId = UUID.randomUUID();
    issueInvoice.issue(
        new IssueInvoiceCommand(sagaId, UUID.randomUUID(), new BigDecimal("25.30"), "COP"));

    relay.publishPending();
    String first = kafka().replies(sagaId, 1).getFirst();
    relay.publishPending();

    assertThat(kafka().replies(sagaId, 1)).containsExactly(first);
    assertThat(invoices(sagaId)).isEqualTo(1);
  }

  @Test
  @DisplayName("Fallo tras enviar permite reenviar sin duplicar emisión")
  void should_keep_same_message_when_mark_fails_after_ack() {
    Mockito.doReturn(AT).when(spiedClock).instant();
    UUID sagaId = UUID.randomUUID();
    issueInvoice.issue(
        new IssueInvoiceCommand(sagaId, UUID.randomUUID(), new BigDecimal("25.30"), "COP"));
    failMark();

    try {
      assertThatThrownBy(relay::publishPending).isInstanceOf(RuntimeException.class);
      assertThat(published(sagaId)).isFalse();
    } finally {
      dropMark();
    }

    relay.publishPending();
    List<String> messages = kafka().replies(sagaId, 2);
    assertThat(messages).hasSize(2);
    assertThat(messages.get(0)).isEqualTo(messages.get(1));
    assertThat(invoices(sagaId)).isEqualTo(1);
  }

  @Test
  @DisplayName("Respuesta pendiente sobrevive al reinicio")
  void should_publish_pending_with_new_relay_when_transport_recovers() {
    Mockito.doReturn(AT).when(spiedClock).instant();
    UUID sagaId = UUID.randomUUID();
    issueInvoice.issue(
        new IssueInvoiceCommand(sagaId, UUID.randomUUID(), new BigDecimal("25.30"), "COP"));
    BillingCheckoutKafkaRelay recreated =
        new BillingCheckoutKafkaRelay(
            jdbc,
            new TransactionTemplate(manager),
            producerFactory(kafka.getBootstrapServers()),
            BillingCheckoutKafka.REPLIES,
            TraceContext.noop());

    recreated.publishPending();

    String message = kafka().replies(sagaId, 1).getFirst();
    JsonNode envelope = JSON.readTree(message);
    assertThat(envelope.path("type").asText()).isEqualTo("InvoiceIssued");
    assertThat(envelope.path("payload").path("issuedAt").asText()).isEqualTo(AT.toString());
    assertThat(invoices(sagaId)).isEqualTo(1);
  }

  private void failMark() {
    jdbc.execute(
        """
        create or replace function fail_billing_mark() returns trigger
        language plpgsql as $$
        begin
          raise exception 'transient' using errcode = '40001';
        end
        $$
        """);
    jdbc.execute(
        """
        create trigger fail_billing_mark before update on billing_checkout_outbox
        for each row execute function fail_billing_mark()
        """);
  }

  private void dropMark() {
    jdbc.execute("drop trigger if exists fail_billing_mark on billing_checkout_outbox");
    jdbc.execute("drop function if exists fail_billing_mark()");
  }

  private void insertPending(UUID sagaId, UUID eventId) {
    jdbc.update(
        """
        insert into billing_checkout_outbox (saga_id, event_id, occurred_at, message)
        values (?, ?, ?, cast(? as jsonb))
        """,
        sagaId,
        eventId,
        java.sql.Timestamp.from(AT),
        """
        {"eventId":"%s","type":"InvoiceIssued","version":1,"occurredAt":"%s","sagaId":"%s",
         "payload":{"invoiceId":"%s","issuedAt":"%s"}}
        """
            .formatted(eventId, AT, sagaId, sagaId, AT));
  }

  private BillingCheckoutKafka kafka() {
    return new BillingCheckoutKafka(kafka.getBootstrapServers());
  }

  private int invoices(UUID sagaId) {
    return jdbc.queryForObject(
        "select count(*) from billing_invoice where saga_id = ?", Integer.class, sagaId);
  }

  private int unpublished(UUID sagaId) {
    return jdbc.queryForObject(
        """
        select count(*) from billing_checkout_outbox
        where saga_id = ? and published_at is null
        """,
        Integer.class,
        sagaId);
  }

  private boolean published(UUID sagaId) {
    return Boolean.TRUE.equals(
        jdbc.queryForObject(
            """
            select bool_and(published_at is not null)
            from billing_checkout_outbox where saga_id = ?
            """,
            Boolean.class,
            sagaId));
  }

  private static ProducerFactory<Object, Object> producerFactory(String bootstrap) {
    Map<String, Object> properties = new HashMap<>();
    properties.put(ProducerConfig.BOOTSTRAP_SERVERS_CONFIG, bootstrap);
    properties.put(ProducerConfig.KEY_SERIALIZER_CLASS_CONFIG, StringSerializer.class);
    properties.put(ProducerConfig.VALUE_SERIALIZER_CLASS_CONFIG, JacksonJsonSerializer.class);
    properties.put(ProducerConfig.MAX_BLOCK_MS_CONFIG, 500);
    properties.put(ProducerConfig.REQUEST_TIMEOUT_MS_CONFIG, 500);
    properties.put(ProducerConfig.DELIVERY_TIMEOUT_MS_CONFIG, 1000);
    return new DefaultKafkaProducerFactory<>(properties);
  }
}
