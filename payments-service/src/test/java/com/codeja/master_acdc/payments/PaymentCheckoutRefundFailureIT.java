package com.codeja.master_acdc.payments;

import static com.github.tomakehurst.wiremock.client.WireMock.aResponse;
import static com.github.tomakehurst.wiremock.client.WireMock.post;
import static com.github.tomakehurst.wiremock.client.WireMock.urlEqualTo;
import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;

import com.github.tomakehurst.wiremock.stubbing.Scenario;
import com.github.tomakehurst.wiremock.stubbing.ServeEvent;
import java.time.Duration;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.JsonNode;

class PaymentCheckoutRefundFailureIT extends PaymentCheckoutITSupport {

  @Test
  @DisplayName("Devolución reenviada retoma la llamada con la misma clave")
  void should_resume_the_refund_with_the_same_key_when_the_command_is_resent() {
    UUID saga = UUID.randomUUID();
    UUID order = UUID.randomUUID();
    try (PaymentCheckoutKafkaProbe probe = probe()) {
      probe.sendCommand(
          saga.toString(), PaymentCheckoutFixtures.capture(saga, order, "10.00", "EUR"));
      awaitCheckoutCommandsConsumed();
      publishAllReplies();
      stubRefundFailureThenApproval(saga);

      probe.sendCommand(saga.toString(), PaymentCheckoutFixtures.refund(saga, order));
      awaitCheckoutCommandsConsumed();

      assertThat(status(saga)).isEqualTo("REFUNDING");
      assertThat(pendingReplies()).isZero();

      var start = probe.endOffsets(PaymentCheckoutKafkaProbe.REPLIES);
      probe.sendCommand(saga.toString(), PaymentCheckoutFixtures.refund(saga, order));
      awaitCheckoutCommandsConsumed();
      publishAllReplies();

      var replies = probe.read(PaymentCheckoutKafkaProbe.REPLIES, start, 1);

      assertReply(replies.get(0), "PaymentRefunded", saga);
      assertThat(status(saga)).isEqualTo("REFUNDED");
      assertThat(refundKeys(saga)).containsOnly("refund-" + saga);
      assertThat(movements(saga, "REFUND")).isEqualTo(1);
      assertThat(movementTotal(saga, "CAPTURE")).isEqualByComparingTo("10.00");
      assertThat(movementTotal(saga, "REFUND")).isEqualByComparingTo("10.00");
      assertThat(net(saga)).isEqualByComparingTo("0.00");
    }
  }

  @Test
  @DisplayName("Devolución fallida no bloquea el siguiente cobro")
  void should_answer_the_next_capture_quickly_when_the_refund_fails() {
    UUID refundSaga = UUID.randomUUID();
    UUID refundOrder = UUID.randomUUID();
    UUID captureSaga = UUID.randomUUID();
    UUID captureOrder = UUID.randomUUID();
    try (PaymentCheckoutKafkaProbe probe = probe()) {
      captureThenOpenCircuit(probe, refundSaga, refundOrder);
      var repliesStart = probe.endOffsets(PaymentCheckoutKafkaProbe.REPLIES);
      var dltStart = probe.endOffsets(PaymentCheckoutKafkaProbe.DLT);

      probe.sendCommand(
          refundSaga.toString(), PaymentCheckoutFixtures.refund(refundSaga, refundOrder));
      awaitCheckoutCommandsConsumed();

      assertThat(status(refundSaga)).isEqualTo("REFUNDING");
      assertThat(pendingReplies()).isZero();

      long started = System.nanoTime();
      probe.sendCommand(
          captureSaga.toString(),
          PaymentCheckoutFixtures.capture(captureSaga, captureOrder, "10.00", "EUR"));
      awaitReplyRow(captureSaga);
      Duration elapsed = Duration.ofNanos(System.nanoTime() - started);

      assertThat(elapsed).isLessThan(Duration.ofSeconds(1));
      assertThat(status(refundSaga)).isEqualTo("REFUNDING");
      assertThat(status(captureSaga)).isEqualTo("UNAVAILABLE");
      publishAllReplies();

      var replies = probe.read(PaymentCheckoutKafkaProbe.REPLIES, repliesStart, 1);

      JsonNode unavailable = JSON.readTree(replies.get(0).value());
      assertThat(replies.get(0).key()).isEqualTo(captureSaga.toString());
      assertThat(unavailable.path("type").asText()).isEqualTo("PaymentUnavailable");
      assertThat(unavailable.path("payload").path("reason").asText())
          .isEqualTo("PAYMENT_GATEWAY_UNAVAILABLE");
      assertThat(probe.read(PaymentCheckoutKafkaProbe.DLT, dltStart, 0)).isEmpty();
    }
  }

  private void sendCapture(PaymentCheckoutKafkaProbe probe, UUID saga, UUID order) {
    probe.sendCommand(
        saga.toString(), PaymentCheckoutFixtures.capture(saga, order, "10.00", "EUR"));
    awaitCheckoutCommandsConsumed();
    publishAllReplies();
  }

  private void captureThenOpenCircuit(PaymentCheckoutKafkaProbe probe, UUID saga, UUID order) {
    sendCapture(probe, saga, order);
    assertThat(status(saga)).isEqualTo("CAPTURED");
    circuitBreakers.circuitBreaker("paymentGateway").transitionToForcedOpenState();
  }

  // La cadena retry hace tres intentos por comando: los tres fallan y el reenvío encuentra el 200.
  private void stubRefundFailureThenApproval(UUID saga) {
    String path = "/payments/" + saga + "/refunds";
    failedRefundAttempt(path, Scenario.STARTED, "second");
    failedRefundAttempt(path, "second", "third");
    failedRefundAttempt(path, "third", "recovered");
    wiremock()
        .register(
            post(urlEqualTo(path))
                .atPriority(1)
                .inScenario("refund-retry")
                .whenScenarioStateIs("recovered")
                .willReturn(
                    aResponse()
                        .withStatus(200)
                        .withHeader("Content-Type", "application/json")
                        .withBody("{\"status\":\"refunded\"}")));
  }

  private void failedRefundAttempt(String path, String from, String to) {
    wiremock()
        .register(
            post(urlEqualTo(path))
                .atPriority(1)
                .inScenario("refund-retry")
                .whenScenarioStateIs(from)
                .willReturn(aResponse().withStatus(503))
                .willSetStateTo(to));
  }

  private void awaitReplyRow(UUID saga) {
    await()
        .atMost(Duration.ofSeconds(30))
        .pollDelay(Duration.ZERO)
        .pollInterval(Duration.ofMillis(10))
        .until(
            () ->
                count("select count(*) from payments.checkout_reply_outbox where saga_id = ?", saga)
                    > 0);
  }

  private List<String> refundKeys(UUID saga) {
    String path = "/payments/" + saga + "/refunds";
    return wiremock().getServeEvents().stream()
        .map(ServeEvent::getRequest)
        .filter(request -> "POST".equals(request.getMethod().value()))
        .filter(request -> path.equals(request.getUrl()))
        .map(request -> request.getHeader("Idempotency-Key"))
        .toList();
  }
}
