package com.codeja.master_acdc.payments;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.UUID;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

class PaymentCheckoutCompensationIT extends PaymentCheckoutITSupport {

  @Test
  @DisplayName("Compensación normal anula el cobro")
  void should_refund_the_charge_when_compensation_is_normal() {
    UUID saga = UUID.randomUUID();
    UUID order = UUID.randomUUID();
    try (PaymentCheckoutKafkaProbe probe = probe()) {
      var start = probe.endOffsets(PaymentCheckoutKafkaProbe.REPLIES);
      probe.sendCommand(
          saga.toString(), PaymentCheckoutFixtures.capture(saga, order, "10.00", "EUR"));
      probe.sendCommand(saga.toString(), PaymentCheckoutFixtures.refund(saga, order));
      awaitCheckoutCommandsConsumed();
      publishAllReplies();

      var replies = probe.read(PaymentCheckoutKafkaProbe.REPLIES, start, 2);

      assertReply(replies.get(0), "PaymentCaptured", saga);
      assertReply(replies.get(1), "PaymentRefunded", saga);
      assertThat(status(saga)).isEqualTo("REFUNDED");
      assertThat(movements(saga, "CAPTURE")).isEqualTo(1);
      assertThat(movements(saga, "REFUND")).isEqualTo(1);
      assertThat(net(saga)).isEqualByComparingTo("0.00");
    }
  }

  @Test
  @DisplayName("Compensación duplicada responde sin otra anulación")
  void should_reply_without_another_refund_when_compensation_repeats() {
    UUID saga = UUID.randomUUID();
    UUID order = UUID.randomUUID();
    try (PaymentCheckoutKafkaProbe probe = probe()) {
      var start = probe.endOffsets(PaymentCheckoutKafkaProbe.REPLIES);
      probe.sendCommand(
          saga.toString(), PaymentCheckoutFixtures.capture(saga, order, "10.00", "EUR"));
      probe.sendCommand(saga.toString(), PaymentCheckoutFixtures.refund(saga, order));
      probe.sendCommand(saga.toString(), PaymentCheckoutFixtures.refund(saga, order));
      awaitCheckoutCommandsConsumed();
      publishAllReplies();

      var replies = probe.read(PaymentCheckoutKafkaProbe.REPLIES, start, 3);

      assertThat(replies).hasSize(3);
      assertReply(replies.get(1), "PaymentRefunded", saga);
      assertReply(replies.get(2), "PaymentRefunded", saga);
      assertThat(movements(saga, "REFUND")).isEqualTo(1);
      assertThat(net(saga)).isEqualByComparingTo("0.00");
    }
  }

  @Test
  @DisplayName("Compensación antes de la acción deja una marca")
  void should_leave_a_mark_when_compensation_precedes_capture() {
    UUID saga = UUID.randomUUID();
    UUID order = UUID.randomUUID();
    try (PaymentCheckoutKafkaProbe probe = probe()) {
      var start = probe.endOffsets(PaymentCheckoutKafkaProbe.REPLIES);
      probe.sendCommand(saga.toString(), PaymentCheckoutFixtures.refund(saga, order));
      awaitCheckoutCommandsConsumed();
      publishAllReplies();

      var replies = probe.read(PaymentCheckoutKafkaProbe.REPLIES, start, 1);

      assertReply(replies.get(0), "PaymentRefunded", saga);
      assertThat(status(saga)).isEqualTo("REFUNDED");
      assertThat(cancelledBeforeCapture(saga)).isTrue();
      assertThat(movements(saga, "CAPTURE")).isZero();
      assertThat(movements(saga, "REFUND")).isZero();
    }
  }

  @Test
  @DisplayName("Acción tardía después de la compensación no cobra")
  void should_decline_when_capture_arrives_after_compensation() {
    UUID saga = UUID.randomUUID();
    UUID order = UUID.randomUUID();
    try (PaymentCheckoutKafkaProbe probe = probe()) {
      var refundStart = probe.endOffsets(PaymentCheckoutKafkaProbe.REPLIES);
      probe.sendCommand(saga.toString(), PaymentCheckoutFixtures.refund(saga, order));
      awaitCheckoutCommandsConsumed();
      publishAllReplies();
      var refunded = probe.read(PaymentCheckoutKafkaProbe.REPLIES, refundStart, 1);
      assertReply(refunded.get(0), "PaymentRefunded", saga);

      var captureStart = probe.endOffsets(PaymentCheckoutKafkaProbe.REPLIES);
      probe.sendCommand(
          saga.toString(), PaymentCheckoutFixtures.capture(saga, order, "10.00", "EUR"));
      awaitCheckoutCommandsConsumed();
      publishAllReplies();
      var declined = probe.read(PaymentCheckoutKafkaProbe.REPLIES, captureStart, 1);

      assertReply(declined.get(0), "PaymentDeclined", saga);
      assertThat(status(saga)).isEqualTo("REFUNDED");
      assertThat(cancelledBeforeCapture(saga)).isTrue();
      assertThat(paymentTotal(saga)).isEqualByComparingTo("10.00");
      assertThat(movements(saga, "CAPTURE")).isZero();
    }
  }

  @Test
  @DisplayName("Compensación de un rechazo no llama a la pasarela")
  void should_refund_without_gateway_when_capture_was_declined() {
    UUID saga = UUID.randomUUID();
    UUID order = UUID.randomUUID();
    try (PaymentCheckoutKafkaProbe probe = probe()) {
      var start = probe.endOffsets(PaymentCheckoutKafkaProbe.REPLIES);
      probe.sendCommand(
          saga.toString(), PaymentCheckoutFixtures.capture(saga, order, "20.00", "EUR"));
      probe.sendCommand(saga.toString(), PaymentCheckoutFixtures.refund(saga, order));
      awaitCheckoutCommandsConsumed();
      publishAllReplies();

      var replies = probe.read(PaymentCheckoutKafkaProbe.REPLIES, start, 2);

      assertReply(replies.get(0), "PaymentDeclined", saga);
      assertReply(replies.get(1), "PaymentRefunded", saga);
      assertThat(status(saga)).isEqualTo("REFUNDED");
      assertThat(movements(saga, "CAPTURE")).isZero();
      assertThat(movements(saga, "REFUND")).isZero();
    }
  }

  @Test
  @DisplayName("Captura repetida después de anular un cobro no lo recrea")
  void should_decline_without_recreating_charge_when_capture_repeats_after_refund() {
    UUID saga = UUID.randomUUID();
    UUID order = UUID.randomUUID();
    try (PaymentCheckoutKafkaProbe probe = probe()) {
      var start = probe.endOffsets(PaymentCheckoutKafkaProbe.REPLIES);
      probe.sendCommand(
          saga.toString(), PaymentCheckoutFixtures.capture(saga, order, "10.00", "EUR"));
      probe.sendCommand(saga.toString(), PaymentCheckoutFixtures.refund(saga, order));
      probe.sendCommand(
          saga.toString(), PaymentCheckoutFixtures.capture(saga, order, "10.00", "EUR"));
      awaitCheckoutCommandsConsumed();
      publishAllReplies();

      var replies = probe.read(PaymentCheckoutKafkaProbe.REPLIES, start, 3);

      assertReply(replies.get(2), "PaymentDeclined", saga);
      assertThat(status(saga)).isEqualTo("REFUNDED");
      assertThat(movements(saga, "CAPTURE")).isEqualTo(1);
      assertThat(movements(saga, "REFUND")).isEqualTo(1);
      assertThat(net(saga)).isEqualByComparingTo("0.00");
    }
  }
}
