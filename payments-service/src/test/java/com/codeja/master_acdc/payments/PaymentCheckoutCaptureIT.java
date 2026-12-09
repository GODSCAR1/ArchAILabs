package com.codeja.master_acdc.payments;

import static org.assertj.core.api.Assertions.assertThat;

import java.math.BigDecimal;
import java.util.UUID;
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
