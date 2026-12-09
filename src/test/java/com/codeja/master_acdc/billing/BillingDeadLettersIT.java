package com.codeja.master_acdc.billing;

import static org.assertj.core.api.Assertions.assertThat;

import com.codeja.master_acdc.IntegrationTest;
import com.codeja.master_acdc.billing.application.port.IssueInvoiceCommand;
import com.codeja.master_acdc.billing.application.port.IssueInvoiceUseCase;
import com.codeja.master_acdc.billing.infrastructure.adapters.in.messaging.BillingCheckoutFailureHandling;
import com.codeja.master_acdc.billing.infrastructure.adapters.in.messaging.BillingRetryPolicyChecks;
import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.OptionalLong;
import java.util.UUID;
import org.apache.kafka.clients.admin.Admin;
import org.apache.kafka.clients.admin.NewTopic;
import org.apache.kafka.clients.consumer.ConsumerRecord;
import org.apache.kafka.clients.consumer.OffsetAndMetadata;
import org.apache.kafka.clients.producer.RecordMetadata;
import org.apache.kafka.common.TopicPartition;
import org.apache.kafka.common.header.Header;
import org.awaitility.Awaitility;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.kafka.core.KafkaAdmin;
import org.testcontainers.kafka.KafkaContainer;

class BillingDeadLettersIT extends IntegrationTest {
  private static final String GROUP = "billing-checkout";

  @Autowired private IssueInvoiceUseCase issueInvoice;
  @Autowired private BillingCheckoutFailureHandling billingFailures;
  @Autowired private KafkaContainer kafka;
  @Autowired private JdbcTemplate jdbc;
  @Autowired private KafkaAdmin kafkaAdmin;

  @Test
  @DisplayName("Veneno no bloquea el siguiente comando válido")
  void should_keep_processing_when_unreadable_command_goes_to_dlt() {
    UUID sagaId = UUID.randomUUID();
    BillingCheckoutKafka kafkaClient = kafka();

    kafkaClient.send(sagaId.toString(), "{esto no es json");
    kafkaClient.send(
        sagaId.toString(),
        BillingCheckoutKafka.issueInvoice(
            UUID.randomUUID(), sagaId, UUID.randomUUID(), "25.30", "COP"));

    ConsumerRecord<String, String> deadLetter =
        kafkaClient.records(BillingCheckoutKafka.DLT, sagaId.toString(), 1).getFirst();
    assertThat(deadLetter.value()).isEqualTo("{esto no es json");
    assertThat(originalHeader(deadLetter, "kafka_dlt-original-topic"))
        .isEqualTo(BillingCheckoutKafka.COMMANDS);
    awaitProjectionConsumers();
    assertThat(replies(sagaId)).isEqualTo(1);
    assertThat(invoices(sagaId)).isEqualTo(1);
  }

  @Test
  @DisplayName("Reutilización incompatible se conserva como anomalía")
  void should_send_conflict_to_dlt_when_saga_is_reused_with_other_data() {
    UUID sagaId = UUID.randomUUID();
    UUID orderId = UUID.randomUUID();
    issueInvoice.issue(new IssueInvoiceCommand(sagaId, orderId, new BigDecimal("25.30"), "COP"));

    kafka()
        .send(
            sagaId.toString(),
            BillingCheckoutKafka.issueInvoice(UUID.randomUUID(), sagaId, orderId, "99.99", "COP"));

    assertThat(kafka().deadLetters(sagaId, 1)).hasSize(1);
    awaitProjectionConsumers();
    assertThat(replies(sagaId)).isEqualTo(1);
    assertThat(invoices(sagaId)).isEqualTo(1);
    assertThat(issuedAt(sagaId)).isNotNull();
  }

  @Test
  @DisplayName("Inesperadas acumulan tres reintentos por registro")
  void should_recover_to_dlt_when_unexpected_failures_exhaust_the_budget() {
    UUID sagaId = UUID.randomUUID();
    jdbc.execute(
        """
        alter table billing_invoice add constraint fail_billing_unexpected
        check (false) not valid
        """);
    try {
      kafka()
          .send(
              sagaId.toString(),
              BillingCheckoutKafka.issueInvoice(
                  UUID.randomUUID(), sagaId, UUID.randomUUID(), "25.30", "COP"));

      assertThat(kafka().deadLetters(sagaId, 1)).hasSize(1);
      awaitProjectionConsumers();
      assertThat(invoices(sagaId)).isZero();
      assertThat(replies(sagaId)).isZero();
    } finally {
      jdbc.execute("alter table billing_invoice drop constraint if exists fail_billing_unexpected");
    }
  }

  @Test
  @DisplayName("Infraestructura caída mantiene pendiente el comando")
  void should_keep_command_pending_when_infrastructure_keeps_failing() {
    UUID sagaId = UUID.randomUUID();
    failTransactions();
    try {
      kafka()
          .send(
              sagaId.toString(),
              BillingCheckoutKafka.issueInvoice(
                  UUID.randomUUID(), sagaId, UUID.randomUUID(), "25.30", "COP"));

      Awaitility.await()
          .atMost(Duration.ofSeconds(30))
          .untilAsserted(() -> assertThat(infrastructureAttempts()).isGreaterThanOrEqualTo(5));
      assertThat(
              kafka().noRecords(BillingCheckoutKafka.DLT, sagaId.toString(), Duration.ofSeconds(2)))
          .isTrue();
      assertThat(invoices(sagaId)).isZero();
      assertThat(replies(sagaId)).isZero();
    } finally {
      dropTransactions();
    }

    awaitProjectionConsumers();
    assertThat(invoices(sagaId)).isEqualTo(1);
    assertThat(replies(sagaId)).isEqualTo(1);
  }

  @Test
  @DisplayName("Veneno y caída del destino de fallos no pierden comandos")
  void should_keep_poison_until_dlt_confirms_when_dlt_does_not_confirm() throws Exception {
    BillingRetryPolicyChecks.assertRetryPolicy();
    Before before = before();
    UUID sagaId = UUID.randomUUID();
    deleteDlt();
    RecordMetadata poison;
    try {
      poison = assertPoisonPending(sagaId);
    } finally {
      createDlt();
    }

    assertDeadLetter(sagaId, poison);
    awaitProjectionConsumers();
    assertThat(committedOffset(poison.partition()).orElse(-1L))
        .as("solo avanza tras conservar el veneno en el DLT")
        .isGreaterThan(poison.offset());
    assertNoBusinessEffects(sagaId, before);
  }

  private RecordMetadata assertPoisonPending(UUID sagaId) throws Exception {
    RecordMetadata poison = kafka().send(sagaId.toString(), "{veneno");
    kafka()
        .send(
            sagaId.toString(),
            BillingCheckoutKafka.issueInvoice(
                UUID.randomUUID(), UUID.randomUUID(), UUID.randomUUID(), "25.30", "COP"));
    Awaitility.await()
        .atMost(Duration.ofSeconds(30))
        .untilAsserted(
            () ->
                assertThat(
                        billingFailures.recoveryFailures(
                            GROUP,
                            BillingCheckoutKafka.COMMANDS,
                            poison.partition(),
                            poison.offset()))
                    .isGreaterThanOrEqualTo(2));
    assertThat(committedOffset(poison.partition()).orElse(-1L))
        .as("el offset confirmado no puede adelantar el mensaje veneno")
        .isIn(-1L, poison.offset());
    assertThat(invoices(sagaId)).isZero();
    assertThat(replies(sagaId)).isZero();
    return poison;
  }

  private void assertDeadLetter(UUID sagaId, RecordMetadata poison) throws Exception {
    ConsumerRecord<String, String> deadLetter =
        kafka().records(BillingCheckoutKafka.DLT, sagaId.toString(), 1).getFirst();
    assertThat(deadLetter.key()).isEqualTo(sagaId.toString());
    assertThat(deadLetter.value()).isEqualTo("{veneno");
    assertThat(deadLetter.partition()).isEqualTo(poison.partition());
    assertThat(originalHeader(deadLetter, "kafka_dlt-original-topic"))
        .isEqualTo(BillingCheckoutKafka.COMMANDS);
    assertThat(intHeader(deadLetter, "kafka_dlt-original-partition")).isEqualTo(poison.partition());
    assertThat(longHeader(deadLetter, "kafka_dlt-original-offset")).isEqualTo(poison.offset());
  }

  private static int intHeader(ConsumerRecord<String, String> record, String name) {
    return java.nio.ByteBuffer.wrap(record.headers().lastHeader(name).value()).getInt();
  }

  private static long longHeader(ConsumerRecord<String, String> record, String name) {
    return java.nio.ByteBuffer.wrap(record.headers().lastHeader(name).value()).getLong();
  }

  private void assertNoBusinessEffects(UUID sagaId, Before before) {
    assertThat(invoices(sagaId)).isZero();
    assertThat(replies(sagaId)).isZero();
    assertThat(orders()).isEqualTo(before.orders());
    assertThat(stock()).isEqualTo(before.stock());
    assertThat(money()).isEqualTo(before.money());
  }

  private Before before() {
    return new Before(orders(), stock(), money());
  }

  private record Before(long orders, long stock, long money) {}

  private long orders() {
    return jdbc.queryForObject("select count(*) from orders", Long.class);
  }

  private long stock() {
    return jdbc.queryForObject("select count(*) from stock", Long.class);
  }

  private long money() {
    return jdbc.queryForObject("select count(*) from checkout_command_outbox", Long.class);
  }

  private long infrastructureAttempts() {
    return jdbc.queryForObject("select last_value from fail_billing_attempts", Long.class);
  }

  private OptionalLong committedOffset(int partition) throws Exception {
    try (Admin admin = Admin.create(kafkaAdmin.getConfigurationProperties())) {
      Map<TopicPartition, OffsetAndMetadata> offsets =
          admin.listConsumerGroupOffsets(GROUP).partitionsToOffsetAndMetadata().get();
      OffsetAndMetadata metadata =
          offsets.get(new TopicPartition(BillingCheckoutKafka.COMMANDS, partition));
      return metadata == null ? OptionalLong.empty() : OptionalLong.of(metadata.offset());
    }
  }

  private void deleteDlt() throws Exception {
    try (Admin admin = Admin.create(kafkaAdmin.getConfigurationProperties())) {
      admin.deleteTopics(List.of(BillingCheckoutKafka.DLT)).all().get();
    }
  }

  private void createDlt() throws Exception {
    try (Admin admin = Admin.create(kafkaAdmin.getConfigurationProperties())) {
      admin.createTopics(List.of(new NewTopic(BillingCheckoutKafka.DLT, 6, (short) 1))).all().get();
    }
  }

  private void failTransactions() {
    jdbc.execute("create sequence if not exists fail_billing_attempts");
    jdbc.execute(
        """
        create or replace function fail_billing_infrastructure() returns trigger
        language plpgsql as $$
        begin
          perform nextval('fail_billing_attempts');
          raise exception 'transient' using errcode = '40001';
          return null;
        end
        $$
        """);
    jdbc.execute(
        """
        create trigger fail_billing_infrastructure before insert or update on billing_invoice
        for each row execute function fail_billing_infrastructure()
        """);
  }

  private void dropTransactions() {
    jdbc.execute("drop trigger if exists fail_billing_infrastructure on billing_invoice");
    jdbc.execute("drop function if exists fail_billing_infrastructure()");
    jdbc.execute("drop sequence if exists fail_billing_attempts");
  }

  private BillingCheckoutKafka kafka() {
    return new BillingCheckoutKafka(kafka.getBootstrapServers());
  }

  private static String originalHeader(ConsumerRecord<String, String> record, String name) {
    Header header = record.headers().lastHeader(name);
    return header == null ? null : new String(header.value(), StandardCharsets.UTF_8);
  }

  private int invoices(UUID sagaId) {
    return jdbc.queryForObject(
        "select count(*) from billing_invoice where saga_id = ?", Integer.class, sagaId);
  }

  private int replies(UUID sagaId) {
    return jdbc.queryForObject(
        "select count(*) from billing_checkout_outbox where saga_id = ?", Integer.class, sagaId);
  }

  private java.time.Instant issuedAt(UUID sagaId) {
    return jdbc.queryForObject(
            "select issued_at from billing_invoice where saga_id = ?",
            java.time.OffsetDateTime.class,
            sagaId)
        .toInstant();
  }
}
