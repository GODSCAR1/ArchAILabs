package com.codeja.master_acdc.payments;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Duration;
import java.util.UUID;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

class PaymentCheckoutSilentIT extends PaymentCheckoutITSupport {

  @Test
  @DisplayName("Un 503 tras los reintentos es incierto y la anulación pasa por la pasarela")
  void should_compensate_through_gateway_when_capture_keeps_returning_503() {
    UUID saga = UUID.randomUUID();
    UUID order = UUID.randomUUID();
    try (PaymentCheckoutKafkaProbe probe = probe()) {
      var start = probe.endOffsets(PaymentCheckoutKafkaProbe.REPLIES);
      int partition =
          probe.sendCommand(
              saga.toString(), PaymentCheckoutFixtures.capture(saga, order, "30.00", "EUR"));
      awaitCheckoutCommandsConsumed();

      assertThat(pendingReplies()).isZero();
      assertThat(status(saga)).isEqualTo("CAPTURE_UNCERTAIN");
      assertThat(charged(saga)).isTrue();
      assertSilenceUntilControl(probe, start, partition, saga);

      var refundStart = probe.endOffsets(PaymentCheckoutKafkaProbe.REPLIES);
      probe.sendCommand(saga.toString(), PaymentCheckoutFixtures.refund(saga, order));
      awaitCheckoutCommandsConsumed();
      publishAllReplies();
      var refunded = probe.read(PaymentCheckoutKafkaProbe.REPLIES, refundStart, 1);

      assertReply(refunded.get(0), "PaymentRefunded", saga);
      assertThat(status(saga)).isEqualTo("REFUNDED");
      assertThat(movements(saga, "CAPTURE")).isZero();
      assertThat(movements(saga, "REFUND")).isEqualTo(1);
    }
  }

  @Test
  @DisplayName("Cobro sin respuesta puede compensarse")
  void should_compensate_when_capture_was_charged_without_response() {
    UUID saga = UUID.randomUUID();
    UUID order = UUID.randomUUID();
    try (PaymentCheckoutKafkaProbe probe = probe()) {
      var start = probe.endOffsets(PaymentCheckoutKafkaProbe.REPLIES);
      int partition =
          probe.sendCommand(
              saga.toString(), PaymentCheckoutFixtures.capture(saga, order, "40.00", "EUR"));
      awaitCheckoutCommandsConsumed();

      assertThat(status(saga)).isEqualTo("CAPTURE_UNCERTAIN");
      assertThat(charged(saga)).isTrue();
      assertThat(movements(saga, "CAPTURE")).isEqualTo(1);
      assertSilenceUntilControl(probe, start, partition, saga);

      var refundStart = probe.endOffsets(PaymentCheckoutKafkaProbe.REPLIES);
      probe.sendCommand(saga.toString(), PaymentCheckoutFixtures.refund(saga, order));
      awaitCheckoutCommandsConsumed();
      publishAllReplies();
      var refunded = probe.read(PaymentCheckoutKafkaProbe.REPLIES, refundStart, 1);

      assertReply(refunded.get(0), "PaymentRefunded", saga);
      assertThat(status(saga)).isEqualTo("REFUNDED");
      assertThat(movements(saga, "REFUND")).isEqualTo(1);
      assertThat(net(saga)).isEqualByComparingTo("0.00");
    }
  }

  @Test
  @DisplayName("Captura incierta duplicada mantiene el silencio")
  void should_keep_silence_when_uncertain_capture_repeats() {
    UUID saga = UUID.randomUUID();
    UUID order = UUID.randomUUID();
    try (PaymentCheckoutKafkaProbe probe = probe()) {
      var start = probe.endOffsets(PaymentCheckoutKafkaProbe.REPLIES);
      int partition =
          probe.sendCommand(
              saga.toString(), PaymentCheckoutFixtures.capture(saga, order, "30.00", "EUR"));
      probe.sendCommand(
          saga.toString(), PaymentCheckoutFixtures.capture(saga, order, "30.00", "EUR"));
      awaitCheckoutCommandsConsumed();

      assertThat(pendingReplies()).isZero();
      assertSilenceUntilControl(probe, start, partition, saga);
      assertThat(movements(saga, "CAPTURE")).isZero();
      assertThat(status(saga)).isEqualTo("CAPTURE_UNCERTAIN");
    }
  }

  private void assertSilenceUntilControl(
      PaymentCheckoutKafkaProbe probe,
      java.util.Map<org.apache.kafka.common.TopicPartition, Long> start,
      int partition,
      UUID silentSaga) {
    circuitBreakers.circuitBreaker("paymentGateway").reset();
    UUID control = UUID.randomUUID();
    probe.sendCommand(
        partition,
        control.toString(),
        PaymentCheckoutFixtures.capture(control, UUID.randomUUID(), "10.00", "EUR"));
    awaitCheckoutCommandsConsumed();
    publishAllReplies();

    var replies = probe.read(PaymentCheckoutKafkaProbe.REPLIES, start, 1, Duration.ofSeconds(1));

    assertReply(replies.get(0), "PaymentCaptured", control);
    assertNoReplyFor(replies, silentSaga);
  }
}
