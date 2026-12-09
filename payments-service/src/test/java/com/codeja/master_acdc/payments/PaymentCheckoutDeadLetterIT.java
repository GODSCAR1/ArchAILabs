package com.codeja.master_acdc.payments;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.reset;

import com.codeja.master_acdc.payments.domain.exception.PaymentConflictException;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.dao.DataAccessResourceFailureException;

class PaymentCheckoutDeadLetterIT extends PaymentCheckoutITSupport {
  private static final String ORIGINAL_TOPIC = "kafka_dlt-original-topic";

  @Test
  @DisplayName("Comando inválido va al DLT sin cambios")
  void should_send_to_dlt_without_changes_when_envelope_is_invalid() {
    UUID saga = UUID.randomUUID();
    UUID order = UUID.randomUUID();
    try (PaymentCheckoutKafkaProbe probe = probe()) {
      var dltStart = probe.endOffsets(PaymentCheckoutKafkaProbe.DLT);
      int malformed = probe.sendCommand(saga.toString(), "{not-json");
      int wrongKey =
          probe.sendCommand(
              UUID.randomUUID().toString(),
              PaymentCheckoutFixtures.capture(saga, order, "10.00", "EUR"));
      int wrongVersion =
          probe.sendCommand(
              saga.toString(),
              PaymentCheckoutFixtures.capture(saga, order, "10.00", "EUR")
                  .replace("\"version\": 1", "\"version\": 2"));
      int wrongCurrency =
          probe.sendCommand(
              saga.toString(),
              PaymentCheckoutFixtures.capture(saga, order, "10.00", "EUR")
                  .replace("\"EUR\"", "\"eur\""));
      awaitCheckoutCommandsConsumed();

      var dlt = probe.read(PaymentCheckoutKafkaProbe.DLT, dltStart, 4);

      assertDltKeepsOrigin(dlt, malformed, wrongKey, wrongVersion, wrongCurrency);
      assertThat(count("select count(*) from payments.checkout_payment")).isZero();
      assertThat(pendingReplies()).isZero();
    }
  }

  private static void assertDltKeepsOrigin(
      java.util.List<org.apache.kafka.clients.consumer.ConsumerRecord<String, byte[]>> dlt,
      int... expectedPartitions) {
    assertThat(dlt).hasSize(expectedPartitions.length);
    assertThat(dlt)
        .allSatisfy(
            record -> {
              assertThat(record.headers().lastHeader(ORIGINAL_TOPIC)).isNotNull();
              assertThat(
                      new String(
                          record.headers().lastHeader(ORIGINAL_TOPIC).value(),
                          java.nio.charset.StandardCharsets.UTF_8))
                  .isEqualTo(PaymentCheckoutKafkaProbe.COMMANDS);
            });
    assertThat(dlt)
        .extracting(record -> record.partition())
        .containsExactlyInAnyOrder(
            java.util.Arrays.stream(expectedPartitions).boxed().toArray(Integer[]::new));
  }

  @Test
  @DisplayName("Saga con datos distintos conserva el pago original")
  void should_keep_the_original_payment_when_saga_data_conflicts() {
    UUID saga = UUID.randomUUID();
    UUID order = UUID.randomUUID();
    try (PaymentCheckoutKafkaProbe probe = probe()) {
      probe.sendCommand(
          saga.toString(), PaymentCheckoutFixtures.capture(saga, order, "10.00", "EUR"));
      awaitCheckoutCommandsConsumed();
      var dltStart = probe.endOffsets(PaymentCheckoutKafkaProbe.DLT);
      probe.sendCommand(
          saga.toString(),
          PaymentCheckoutFixtures.capture(saga, UUID.randomUUID(), "10.00", "EUR"));
      probe.sendCommand(
          saga.toString(), PaymentCheckoutFixtures.capture(saga, order, "11.00", "EUR"));
      probe.sendCommand(
          saga.toString(), PaymentCheckoutFixtures.capture(saga, order, "10.00", "USD"));
      awaitCheckoutCommandsConsumed();

      var dlt = probe.read(PaymentCheckoutKafkaProbe.DLT, dltStart, 3);

      assertThat(dlt).hasSize(3);
      assertThat(status(saga)).isEqualTo("CAPTURED");
      assertThat(paymentTotal(saga)).isEqualByComparingTo("10.00");
      assertThat(movements(saga, "CAPTURE")).isEqualTo(1);
      assertThat(movementTotal(saga, "CAPTURE")).isEqualByComparingTo("10.00");
    }
  }

  @Test
  @DisplayName("Infraestructura admitida se reintenta sin agotamiento")
  void should_retry_wrapped_infrastructure_when_failure_is_recoverable() {
    UUID saga = UUID.randomUUID();
    AtomicInteger calls = new AtomicInteger();
    try (PaymentCheckoutKafkaProbe probe = probe()) {
      var repliesStart = probe.endOffsets(PaymentCheckoutKafkaProbe.REPLIES);
      var dltStart = probe.endOffsets(PaymentCheckoutKafkaProbe.DLT);
      doAnswer(
              invocation -> {
                if (calls.getAndIncrement() == 0) {
                  throw new RuntimeException(
                      "wrapper", new DataAccessResourceFailureException("infra"));
                }
                return invocation.callRealMethod();
              })
          .when(spiedCapturePayment)
          .capture(any());
      probe.sendCommand(
          saga.toString(),
          PaymentCheckoutFixtures.capture(saga, UUID.randomUUID(), "10.00", "EUR"));
      awaitCheckoutCommandsConsumed();
      publishAllReplies();

      var replies = probe.read(PaymentCheckoutKafkaProbe.REPLIES, repliesStart, 1);
      var dlt = probe.read(PaymentCheckoutKafkaProbe.DLT, dltStart, 0);

      assertReply(replies.get(0), "PaymentCaptured", saga);
      assertThat(dlt).isEmpty();
      assertThat(status(saga)).isEqualTo("CAPTURED");
    } finally {
      reset(spiedCapturePayment);
    }
  }

  @Test
  @DisplayName("Inesperadas alternadas conservan el presupuesto del registro")
  void should_exhaust_the_unexpected_budget_when_failures_alternate() {
    UUID saga = UUID.randomUUID();
    AtomicInteger calls = new AtomicInteger();
    try (PaymentCheckoutKafkaProbe probe = probe()) {
      var dltStart = probe.endOffsets(PaymentCheckoutKafkaProbe.DLT);
      doAnswer(
              invocation -> {
                int call = calls.getAndIncrement();
                if (call % 2 == 0) {
                  throw new IllegalStateException("unexpected");
                }
                throw new NullPointerException();
              })
          .when(spiedCapturePayment)
          .capture(any());
      probe.sendCommand(
          saga.toString(),
          PaymentCheckoutFixtures.capture(saga, UUID.randomUUID(), "10.00", "EUR"));
      awaitCheckoutCommandsConsumed();

      var dlt = probe.read(PaymentCheckoutKafkaProbe.DLT, dltStart, 1);

      assertThat(dlt).hasSize(1);
      assertThat(count("select count(*) from payments.checkout_payment where id = ?", saga))
          .isZero();
    } finally {
      reset(spiedCapturePayment);
    }
  }

  @Test
  @DisplayName("Veneno prevalece sobre infraestructura envuelta")
  void should_send_to_dlt_without_retries_when_poison_is_prioritary() {
    UUID saga = UUID.randomUUID();
    try (PaymentCheckoutKafkaProbe probe = probe()) {
      var dltStart = probe.endOffsets(PaymentCheckoutKafkaProbe.DLT);
      doThrow(new RuntimeException("wrapper", new PaymentConflictException(saga, "poison")))
          .when(spiedCapturePayment)
          .capture(any());
      probe.sendCommand(
          saga.toString(),
          PaymentCheckoutFixtures.capture(saga, UUID.randomUUID(), "10.00", "EUR"));
      awaitCheckoutCommandsConsumed();

      var dlt = probe.read(PaymentCheckoutKafkaProbe.DLT, dltStart, 1);

      assertThat(dlt).hasSize(1);
      assertThat(count("select count(*) from payments.checkout_payment where id = ?", saga))
          .isZero();
    } finally {
      reset(spiedCapturePayment);
    }
  }
}
