package com.codeja.master_acdc.payments;

import static org.assertj.core.api.Assertions.assertThat;

import com.codeja.master_acdc.IntegrationTest;
import com.codeja.master_acdc.payments.infrastructure.adapters.out.messaging.PaymentRepliesKafkaRelay;
import java.math.BigDecimal;
import java.time.Duration;
import java.time.OffsetDateTime;
import java.util.List;
import java.util.UUID;
import java.util.regex.Pattern;
import org.apache.kafka.clients.consumer.ConsumerRecord;
import org.awaitility.Awaitility;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.JdbcTemplate;
import org.testcontainers.kafka.KafkaContainer;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/** Base de los IT del participante: sonda Kafka, relay determinista y consultas de estado. */
abstract class PaymentCheckoutITSupport extends IntegrationTest {
  protected static final Pattern UUID_PATTERN =
      Pattern.compile(
          "^[0-9a-fA-F]{8}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{12}$");
  private static final JsonMapper JSON = JsonMapper.builder().build();

  @Autowired protected KafkaContainer kafka;
  @Autowired protected JdbcTemplate jdbc;
  @Autowired protected PaymentRepliesKafkaRelay relay;

  protected PaymentCheckoutKafkaProbe probe() {
    return new PaymentCheckoutKafkaProbe(kafka.getBootstrapServers());
  }

  /** Publica el outbox pendiente; el relay no se ejecuta solo en tests. */
  protected void publishAllReplies() {
    Awaitility.await()
        .atMost(Duration.ofSeconds(30))
        .pollInterval(Duration.ofMillis(50))
        .until(
            () -> {
              relay.publishPending();
              return pendingReplies() == 0L;
            });
  }

  protected long pendingReplies() {
    return count("select count(*) from payments.checkout_reply_outbox where published_at is null");
  }

  protected long count(String sql, Object... arguments) {
    return jdbc.queryForObject(sql, Long.class, arguments);
  }

  protected String status(UUID sagaId) {
    return jdbc.queryForObject(
        "select status from payments.checkout_payment where id = ?", String.class, sagaId);
  }

  protected BigDecimal paymentTotal(UUID sagaId) {
    return jdbc.queryForObject(
        "select total from payments.checkout_payment where id = ?", BigDecimal.class, sagaId);
  }

  protected boolean charged(UUID sagaId) {
    return Boolean.TRUE.equals(
        jdbc.queryForObject(
            "select charged from payments.checkout_payment where id = ?", Boolean.class, sagaId));
  }

  protected boolean cancelledBeforeCapture(UUID sagaId) {
    return Boolean.TRUE.equals(
        jdbc.queryForObject(
            "select cancelled_before_capture from payments.checkout_payment where id = ?",
            Boolean.class,
            sagaId));
  }

  protected long movements(UUID sagaId, String operation) {
    return count(
        """
        select count(*) from payments.fake_gateway_operation
        where payment_id = ? and operation = ?
        """,
        sagaId,
        operation);
  }

  protected BigDecimal movementTotal(UUID sagaId, String operation) {
    return jdbc.queryForObject(
        """
        select coalesce(sum(amount), 0) from payments.fake_gateway_operation
        where payment_id = ? and operation = ?
        """,
        BigDecimal.class,
        sagaId,
        operation);
  }

  protected BigDecimal net(UUID sagaId) {
    return movementTotal(sagaId, "CAPTURE").subtract(movementTotal(sagaId, "REFUND"));
  }

  protected static void assertReply(
      ConsumerRecord<String, byte[]> record, String expectedType, UUID expectedSaga) {
    JsonNode message = JSON.readTree(record.value());
    assertThat(record.key()).isEqualTo(expectedSaga.toString());
    assertThat(message.path("type").asText()).isEqualTo(expectedType);
    assertThat(message.path("version").asInt()).isEqualTo(1);
    assertThat(message.path("sagaId").asText()).isEqualTo(expectedSaga.toString());
    assertThat(message.path("eventId").asText()).matches(UUID_PATTERN);
    assertThat(OffsetDateTime.parse(message.path("occurredAt").asText())).isNotNull();
    assertThat(message.path("payload").isObject()).isTrue();
    assertThat(message.path("payload").isEmpty()).isTrue();
  }

  protected static void assertNoReplyFor(
      List<ConsumerRecord<String, byte[]>> records, UUID sagaId) {
    assertThat(records)
        .noneMatch(
            record ->
                JSON.readTree(record.value()).path("sagaId").asText().equals(sagaId.toString()));
  }

  /** Verifica que el comando se procesó en la misma partición que un control posterior. */
  protected static void assertCommandConsumed(
      PaymentCheckoutKafkaProbe probe, int partition, UUID controlSaga, UUID controlOrder) {
    probe.sendCommand(
        partition,
        controlSaga.toString(),
        PaymentCheckoutFixtures.capture(controlSaga, controlOrder, "10.00", "EUR"));
  }
}
