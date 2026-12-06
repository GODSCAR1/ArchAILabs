package com.codeja.master_acdc.inventory;

import static org.assertj.core.api.Assertions.assertThat;

import com.codeja.master_acdc.IntegrationTest;
import com.codeja.master_acdc.inventory.application.port.ReserveCheckoutStockCommand;
import com.codeja.master_acdc.inventory.application.port.ReserveCheckoutStockUseCase;
import com.codeja.master_acdc.inventory.domain.model.StockLine;
import com.codeja.master_acdc.inventory.infrastructure.adapters.in.messaging.InventoryCheckoutFailureHandling;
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

class InventoryCheckoutDeadLetterIT extends IntegrationTest {
  private static final UUID A = UUID.fromString("11111111-1111-1111-1111-111111111111");
  private static final String GROUP = "inventory-checkout";

  @Autowired private ReserveCheckoutStockUseCase reserve;
  @Autowired private InventoryCheckoutFailureHandling checkoutFailures;
  @Autowired private KafkaContainer kafka;
  @Autowired private JdbcTemplate jdbc;
  @Autowired private KafkaAdmin kafkaAdmin;

  @Test
  @DisplayName("Veneno no bloquea el siguiente comando válido")
  void should_keep_processing_when_unreadable_command_goes_to_dlt() {
    insert(A, 10);
    UUID sagaId = UUID.randomUUID();
    InventoryCheckoutKafka kafkaClient = kafka();

    kafkaClient.send(sagaId.toString(), "{esto no es json");
    kafkaClient.send(
        sagaId.toString(),
        InventoryCheckoutKafka.reserveStock(
            UUID.randomUUID(), sagaId, UUID.randomUUID(), InventoryCheckoutKafka.line(A, 2)));

    ConsumerRecord<String, String> deadLetter =
        kafkaClient.records(InventoryCheckoutKafka.DLT, sagaId.toString(), 1).getFirst();
    assertThat(deadLetter.value()).isEqualTo("{esto no es json");
    assertThat(originalHeader(deadLetter, "kafka_dlt-original-topic"))
        .isEqualTo(InventoryCheckoutKafka.COMMANDS);
    awaitProjectionConsumers();
    assertThat(replyCount(sagaId)).isEqualTo(1);
    assertThat(available(A)).isEqualTo(8);
  }

  @Test
  @DisplayName("Comando contradictorio se conserva como veneno")
  void should_send_conflicting_command_to_dlt_when_order_differs() {
    insert(A, 10);
    UUID sagaId = UUID.randomUUID();
    UUID orderId = UUID.randomUUID();
    reserve.reserve(new ReserveCheckoutStockCommand(sagaId, orderId, lines(A, 2)));

    kafka()
        .send(
            sagaId.toString(),
            InventoryCheckoutKafka.reserveStock(
                UUID.randomUUID(), sagaId, UUID.randomUUID(), InventoryCheckoutKafka.line(A, 2)));

    assertThat(kafka().deadLetters(sagaId, 1)).hasSize(1);
    awaitProjectionConsumers();
    assertThat(replyCount(sagaId)).isEqualTo(1);
    assertThat(available(A)).isEqualTo(8);
    assertThat(state(sagaId)).isEqualTo("ACTIVE");
  }

  @Test
  @DisplayName("Una marca anticipada reconoce sus primeras líneas y rechaza las contradictorias")
  void should_keep_mark_when_late_lines_contradict_known_lines() {
    UUID sagaId = UUID.randomUUID();
    UUID orderId = UUID.randomUUID();
    kafka()
        .send(
            sagaId.toString(),
            InventoryCheckoutKafka.releaseStock(UUID.randomUUID(), sagaId, orderId));
    kafka()
        .send(
            sagaId.toString(),
            InventoryCheckoutKafka.reserveStock(
                UUID.randomUUID(), sagaId, orderId, InventoryCheckoutKafka.line(A, 2)));
    awaitProjectionConsumers();

    kafka()
        .send(
            sagaId.toString(),
            InventoryCheckoutKafka.reserveStock(
                UUID.randomUUID(), sagaId, orderId, InventoryCheckoutKafka.line(A, 9)));

    assertThat(kafka().deadLetters(sagaId, 1)).hasSize(1);
    awaitProjectionConsumers();
    assertThat(replyCount(sagaId)).isEqualTo(2);
    assertThat(state(sagaId)).isEqualTo("RELEASED");
    assertThat(cancelled(sagaId)).isTrue();
    assertThat(stockEventCount()).isZero();
  }

  @Test
  @DisplayName("Inesperadas acumulan tres reintentos por registro")
  void should_recover_to_dlt_when_unexpected_failures_exhaust_the_budget() {
    insert(A, 10);
    UUID sagaId = UUID.randomUUID();
    jdbc.execute(
        """
        alter table stock_reservation add constraint fail_checkout_unexpected
        check (false) not valid
        """);
    try {
      kafka()
          .send(
              sagaId.toString(),
              InventoryCheckoutKafka.reserveStock(
                  UUID.randomUUID(), sagaId, UUID.randomUUID(), InventoryCheckoutKafka.line(A, 2)));

      assertThat(kafka().deadLetters(sagaId, 1)).hasSize(1);
      assertThat(available(A)).isEqualTo(10);
      assertThat(state(sagaId)).isNull();
      assertThat(replyCount(sagaId)).isZero();
    } finally {
      jdbc.execute(
          "alter table stock_reservation drop constraint if exists fail_checkout_unexpected");
    }
  }

  @Test
  @DisplayName("Infraestructura caída mantiene pendiente el comando")
  void should_keep_command_pending_when_infrastructure_keeps_failing() throws Exception {
    insert(A, 10);
    UUID sagaId = UUID.randomUUID();
    failTransactions();
    try {
      kafka()
          .send(
              sagaId.toString(),
              InventoryCheckoutKafka.reserveStock(
                  UUID.randomUUID(), sagaId, UUID.randomUUID(), InventoryCheckoutKafka.line(A, 2)));

      Awaitility.await()
          .atMost(Duration.ofSeconds(30))
          .untilAsserted(() -> assertThat(infrastructureAttempts()).isGreaterThanOrEqualTo(5));
      assertThat(
              kafka()
                  .noRecords(InventoryCheckoutKafka.DLT, sagaId.toString(), Duration.ofSeconds(2)))
          .isTrue();
      assertThat(state(sagaId)).isNull();
      assertThat(replyCount(sagaId)).isZero();
      assertThat(available(A)).isEqualTo(10);
    } finally {
      dropTransactions();
    }

    awaitProjectionConsumers();
    assertThat(replyCount(sagaId)).isEqualTo(1);
    assertThat(available(A)).isEqualTo(8);
    assertThat(stockEventCount()).isEqualTo(1);
  }

  @Test
  @DisplayName("DLT no confirmado impide adelantar el offset")
  void should_not_advance_offset_when_dlt_does_not_confirm() throws Exception {
    insert(A, 10);
    UUID sagaId = UUID.randomUUID();
    deleteDlt();
    try {
      RecordMetadata poison = kafka().send(sagaId.toString(), "{veneno");
      kafka()
          .send(
              sagaId.toString(),
              InventoryCheckoutKafka.reserveStock(
                  UUID.randomUUID(), sagaId, UUID.randomUUID(), InventoryCheckoutKafka.line(A, 2)));

      Awaitility.await()
          .atMost(Duration.ofSeconds(30))
          .untilAsserted(
              () ->
                  assertThat(
                          checkoutFailures.recoveryFailures(
                              GROUP,
                              InventoryCheckoutKafka.COMMANDS,
                              poison.partition(),
                              poison.offset()))
                      .isGreaterThanOrEqualTo(2));
      assertThat(committedOffset(poison.partition()).orElse(-1L))
          .as("el offset confirmado no puede adelantar el mensaje veneno")
          .isIn(-1L, poison.offset());
      assertThat(state(sagaId)).isNull();
      assertThat(replyCount(sagaId)).isZero();
      assertThat(available(A)).isEqualTo(10);
    } finally {
      createDlt();
    }

    assertThat(kafka().deadLetters(sagaId, 1)).hasSize(1);
    awaitProjectionConsumers();
    assertThat(replyCount(sagaId)).isEqualTo(1);
    assertThat(available(A)).isEqualTo(8);
  }

  private long infrastructureAttempts() {
    return jdbc.queryForObject("select last_value from fail_checkout_attempts", Long.class);
  }

  private OptionalLong committedOffset(int partition) throws Exception {
    try (Admin admin = Admin.create(kafkaAdmin.getConfigurationProperties())) {
      Map<TopicPartition, OffsetAndMetadata> offsets =
          admin.listConsumerGroupOffsets(GROUP).partitionsToOffsetAndMetadata().get();
      OffsetAndMetadata metadata =
          offsets.get(new TopicPartition(InventoryCheckoutKafka.COMMANDS, partition));
      return metadata == null ? OptionalLong.empty() : OptionalLong.of(metadata.offset());
    }
  }

  private void deleteDlt() throws Exception {
    try (Admin admin = Admin.create(kafkaAdmin.getConfigurationProperties())) {
      admin.deleteTopics(List.of(InventoryCheckoutKafka.DLT)).all().get();
    }
  }

  private void createDlt() throws Exception {
    try (Admin admin = Admin.create(kafkaAdmin.getConfigurationProperties())) {
      admin
          .createTopics(List.of(new NewTopic(InventoryCheckoutKafka.DLT, 6, (short) 1)))
          .all()
          .get();
    }
  }

  private void failTransactions() {
    jdbc.execute("create sequence if not exists fail_checkout_attempts");
    jdbc.execute(
        """
        create or replace function fail_checkout_infrastructure() returns trigger
        language plpgsql as $$
        begin
          perform nextval('fail_checkout_attempts');
          raise exception 'transient' using errcode = '40001';
          return null;
        end
        $$
        """);
    jdbc.execute(
        """
        create trigger fail_checkout_infrastructure before insert or update on stock_reservation
        for each row execute function fail_checkout_infrastructure()
        """);
  }

  private void dropTransactions() {
    jdbc.execute("drop trigger if exists fail_checkout_infrastructure on stock_reservation");
    jdbc.execute("drop function if exists fail_checkout_infrastructure()");
    jdbc.execute("drop sequence if exists fail_checkout_attempts");
  }

  private InventoryCheckoutKafka kafka() {
    return new InventoryCheckoutKafka(kafka.getBootstrapServers());
  }

  private static String originalHeader(ConsumerRecord<String, String> record, String name) {
    Header header = record.headers().lastHeader(name);
    return header == null ? null : new String(header.value(), StandardCharsets.UTF_8);
  }

  private void insert(UUID productId, int available) {
    jdbc.update(
        "insert into stock (product_id, available, stock_version) values (?, ?, 1)",
        productId,
        available);
  }

  private static List<StockLine> lines(UUID productId, int quantity) {
    return List.of(new StockLine(productId, quantity));
  }

  private int available(UUID productId) {
    return jdbc.queryForObject(
        "select available from stock where product_id = ?", Integer.class, productId);
  }

  private String state(UUID sagaId) {
    List<String> states =
        jdbc.queryForList(
            "select state from stock_reservation where saga_id = ?", String.class, sagaId);
    return states.isEmpty() ? null : states.getFirst();
  }

  private boolean cancelled(UUID sagaId) {
    return Boolean.TRUE.equals(
        jdbc.queryForObject(
            "select cancelled_before_creation from stock_reservation where saga_id = ?",
            Boolean.class,
            sagaId));
  }

  private int replyCount(UUID sagaId) {
    return jdbc.queryForObject(
        "select count(*) from inventory_checkout_outbox where saga_id = ?", Integer.class, sagaId);
  }

  private int stockEventCount() {
    return jdbc.queryForObject("select count(*) from inventory_stock_outbox", Integer.class);
  }
}
