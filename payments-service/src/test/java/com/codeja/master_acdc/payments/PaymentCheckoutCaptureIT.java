package com.codeja.master_acdc.payments;

import static com.github.tomakehurst.wiremock.client.WireMock.aResponse;
import static com.github.tomakehurst.wiremock.client.WireMock.post;
import static com.github.tomakehurst.wiremock.client.WireMock.urlEqualTo;
import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;

import com.codeja.master_acdc.payments.application.port.CapturePaymentCommand;
import com.codeja.master_acdc.payments.application.port.PaymentDetail;
import java.math.BigDecimal;
import java.time.Duration;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

class PaymentCheckoutCaptureIT extends PaymentCheckoutITSupport {

  @Test
  @DisplayName("Captura aprobada cobra el total fijado")
  void should_charge_the_fixed_total_when_capture_is_approved() {
    UUID saga = UUID.randomUUID();
    UUID order = UUID.randomUUID();
    try (PaymentCheckoutKafkaProbe probe = probe()) {
      var start = probe.endOffsets(PaymentCheckoutKafkaProbe.REPLIES);
      probe.sendCommand(
          saga.toString(), PaymentCheckoutFixtures.capture(saga, order, "10.00", "EUR"));
      awaitCheckoutCommandsConsumed();
      publishAllReplies();

      var replies = probe.read(PaymentCheckoutKafkaProbe.REPLIES, start, 1);

      assertReply(replies.get(0), "PaymentCaptured", saga);
      assertThat(status(saga)).isEqualTo("CAPTURED");
      assertThat(paymentTotal(saga)).isEqualByComparingTo("10.00");
      assertThat(charged(saga)).isTrue();
      assertThat(movements(saga, "CAPTURE")).isEqualTo(1);
      assertThat(movementTotal(saga, "CAPTURE")).isEqualByComparingTo("10.00");
    }
  }

  @Test
  @DisplayName("La pasarela lenta no retiene la conexión")
  void should_not_hold_a_connection_when_gateway_is_slow() throws Exception {
    UUID saga = UUID.randomUUID();
    UUID order = UUID.randomUUID();
    wiremock()
        .register(
            post(urlEqualTo("/payments"))
                .atPriority(1)
                .willReturn(
                    aResponse()
                        .withStatus(200)
                        .withHeader("Content-Type", "application/json")
                        .withBody("{\"status\":\"approved\"}")
                        .withFixedDelay(1_500)));

    try (ExecutorService executor = Executors.newSingleThreadExecutor()) {
      Future<PaymentDetail> capture =
          executor.submit(
              () ->
                  spiedCapturePayment.capture(
                      new CapturePaymentCommand(saga, order, new BigDecimal("10.00"), "EUR")));

      await().atMost(Duration.ofSeconds(10)).until(() -> !captureKeys(saga).isEmpty());

      assertThat(status(saga)).isEqualTo("CAPTURING");
      assertThat(idleInTransaction()).isZero();

      capture.get(10, TimeUnit.SECONDS);
    }

    assertThat(status(saga)).isEqualTo("CAPTURED");
    assertThat(movements(saga, "CAPTURE")).isEqualTo(1);
  }

  @Test
  @DisplayName("Reenvío del comando no cobra dos veces")
  void should_resume_with_the_same_key_when_capture_was_in_progress() {
    UUID saga = UUID.randomUUID();
    UUID order = UUID.randomUUID();
    jdbc.update(
        """
        insert into payments.checkout_payment
          (id, order_id, total, currency, status, charged, cancelled_before_capture,
           created_at, updated_at)
        values (?, ?, ?, ?, 'CAPTURING', false, false, now(), now())
        """,
        saga,
        order,
        new BigDecimal("10.00"),
        "EUR");

    try (PaymentCheckoutKafkaProbe probe = probe()) {
      var start = probe.endOffsets(PaymentCheckoutKafkaProbe.REPLIES);
      probe.sendCommand(
          saga.toString(), PaymentCheckoutFixtures.capture(saga, order, "10.00", "EUR"));
      awaitCheckoutCommandsConsumed();
      publishAllReplies();

      var replies = probe.read(PaymentCheckoutKafkaProbe.REPLIES, start, 1);

      assertThat(replies).hasSize(1);
      assertReply(replies.get(0), "PaymentCaptured", saga);
      assertThat(status(saga)).isEqualTo("CAPTURED");
      assertThat(charged(saga)).isTrue();
      assertThat(movements(saga, "CAPTURE")).isEqualTo(1);
      assertThat(captureKeys(saga)).containsOnly("capture-" + saga);
    }
  }

  private List<String> captureKeys(UUID saga) {
    return wiremock().getServeEvents().stream()
        .map(event -> event.getRequest().getHeader("Idempotency-Key"))
        .filter(key -> ("capture-" + saga).equals(key))
        .toList();
  }

  private long idleInTransaction() {
    return count(
        """
        select count(*) from pg_stat_activity
        where datname = current_database() and state = 'idle in transaction'
        """);
  }

  @Test
  @DisplayName("Captura acepta cero y el máximo contractual")
  void should_accept_zero_and_maximum_when_capture_is_contractual() {
    UUID zeroSaga = UUID.randomUUID();
    UUID maxSaga = UUID.randomUUID();
    try (PaymentCheckoutKafkaProbe probe = probe()) {
      var start = probe.endOffsets(PaymentCheckoutKafkaProbe.REPLIES);
      probe.sendCommand(
          zeroSaga.toString(),
          PaymentCheckoutFixtures.capture(zeroSaga, UUID.randomUUID(), "0", "EUR"));
      probe.sendCommand(
          maxSaga.toString(),
          PaymentCheckoutFixtures.capture(
              maxSaga, UUID.randomUUID(), "99999999999999999.99", "EUR"));
      awaitCheckoutCommandsConsumed();
      publishAllReplies();

      var replies = probe.read(PaymentCheckoutKafkaProbe.REPLIES, start, 2);

      assertThat(replies).hasSize(2);
      assertThat(replies)
          .extracting(record -> record.key())
          .containsExactlyInAnyOrder(zeroSaga.toString(), maxSaga.toString());
      assertThat(paymentTotal(zeroSaga)).isEqualByComparingTo(BigDecimal.ZERO);
      assertThat(paymentTotal(maxSaga))
          .isEqualByComparingTo(new BigDecimal("99999999999999999.99"));
      assertThat(movementTotal(zeroSaga, "CAPTURE")).isEqualByComparingTo(BigDecimal.ZERO);
      assertThat(movementTotal(maxSaga, "CAPTURE"))
          .isEqualByComparingTo(new BigDecimal("99999999999999999.99"));
    }
  }

  @Test
  @DisplayName("Captura rechazada no cobra")
  void should_not_charge_when_capture_is_declined() {
    UUID saga = UUID.randomUUID();
    UUID order = UUID.randomUUID();
    try (PaymentCheckoutKafkaProbe probe = probe()) {
      var start = probe.endOffsets(PaymentCheckoutKafkaProbe.REPLIES);
      probe.sendCommand(
          saga.toString(), PaymentCheckoutFixtures.capture(saga, order, "20.00", "EUR"));
      awaitCheckoutCommandsConsumed();
      publishAllReplies();

      var replies = probe.read(PaymentCheckoutKafkaProbe.REPLIES, start, 1);

      assertReply(replies.get(0), "PaymentDeclined", saga);
      assertThat(status(saga)).isEqualTo("DECLINED");
      assertThat(charged(saga)).isFalse();
      assertThat(movements(saga, "CAPTURE")).isZero();
    }
  }

  @Test
  @DisplayName("Captura duplicada conserva un solo cobro")
  void should_keep_one_charge_when_capture_repeats() {
    UUID saga = UUID.randomUUID();
    UUID order = UUID.randomUUID();
    try (PaymentCheckoutKafkaProbe probe = probe()) {
      var start = probe.endOffsets(PaymentCheckoutKafkaProbe.REPLIES);
      probe.sendCommand(
          saga.toString(), PaymentCheckoutFixtures.capture(saga, order, "10.00", "EUR"));
      probe.sendCommand(
          saga.toString(), PaymentCheckoutFixtures.capture(saga, order, "10.00", "EUR"));
      awaitCheckoutCommandsConsumed();
      publishAllReplies();

      var replies = probe.read(PaymentCheckoutKafkaProbe.REPLIES, start, 2);

      assertThat(replies).hasSize(2);
      replies.forEach(reply -> assertReply(reply, "PaymentCaptured", saga));
      assertThat(movements(saga, "CAPTURE")).isEqualTo(1);
      assertThat(status(saga)).isEqualTo("CAPTURED");
    }
  }

  @Test
  @DisplayName("Captura rechazada duplicada conserva el rechazo")
  void should_keep_the_decline_when_declined_capture_repeats() {
    UUID saga = UUID.randomUUID();
    UUID order = UUID.randomUUID();
    try (PaymentCheckoutKafkaProbe probe = probe()) {
      var start = probe.endOffsets(PaymentCheckoutKafkaProbe.REPLIES);
      probe.sendCommand(
          saga.toString(), PaymentCheckoutFixtures.capture(saga, order, "20.00", "EUR"));
      probe.sendCommand(
          saga.toString(), PaymentCheckoutFixtures.capture(saga, order, "20.00", "EUR"));
      awaitCheckoutCommandsConsumed();
      publishAllReplies();

      var replies = probe.read(PaymentCheckoutKafkaProbe.REPLIES, start, 2);

      assertThat(replies).hasSize(2);
      replies.forEach(reply -> assertReply(reply, "PaymentDeclined", saga));
      assertThat(movements(saga, "CAPTURE")).isZero();
      assertThat(status(saga)).isEqualTo("DECLINED");
    }
  }

  @Test
  @DisplayName("Comando inválido va al DLT sin cambios")
  void should_send_to_dlt_without_payment_when_envelope_is_invalid() {
    UUID saga = UUID.randomUUID();
    try (PaymentCheckoutKafkaProbe probe = probe()) {
      var dltStart = probe.endOffsets(PaymentCheckoutKafkaProbe.DLT);
      probe.sendCommand(
          "0c5d1f8e-2a4b-4c6d-8e0f-1a2b3c4d5e03",
          PaymentCheckoutFixtures.capture(saga, UUID.randomUUID(), "10.00", "EUR"));
      awaitCheckoutCommandsConsumed();

      var dlt = probe.read(PaymentCheckoutKafkaProbe.DLT, dltStart, 1);

      assertThat(dlt).hasSize(1);
      assertThat(dlt.get(0).headers().lastHeader("kafka_dlt-original-topic")).isNotNull();
      assertThat(count("select count(*) from payments.checkout_payment where id = ?", saga))
          .isZero();
      assertThat(pendingReplies()).isZero();
    }
  }
}
