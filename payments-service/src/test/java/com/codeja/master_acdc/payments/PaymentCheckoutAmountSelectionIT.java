package com.codeja.master_acdc.payments;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.Map;
import java.util.UUID;
import java.util.stream.Collectors;
import org.apache.kafka.clients.consumer.ConsumerRecord;
import org.apache.kafka.common.TopicPartition;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/**
 * Los cuatro importes del contrato, a través del participante real, contra los stubs de WireMock.
 */
class PaymentCheckoutAmountSelectionIT extends PaymentCheckoutITSupport {

  @Test
  @DisplayName("Configuración propia selecciona los cuatro comportamientos")
  void should_select_each_behavior_when_amount_matches_its_configuration() {
    UUID approved = UUID.randomUUID();
    UUID declined = UUID.randomUUID();
    UUID noResponse = UUID.randomUUID();
    UUID capturedNoResponse = UUID.randomUUID();
    UUID other = UUID.randomUUID();
    try (PaymentCheckoutKafkaProbe probe = probe()) {
      var start = probe.endOffsets(PaymentCheckoutKafkaProbe.REPLIES);
      send(probe, approved, "10.00");
      send(probe, declined, "20.00");
      send(probe, other, "50.00");
      awaitCheckoutCommandsConsumed();
      // Los cobros sin respuesta abren el circuito; se separan para no teñir los aprobados.
      circuitBreakers.circuitBreaker("paymentGateway").reset();
      send(probe, noResponse, "30.00");
      send(probe, capturedNoResponse, "40.00");
      awaitCheckoutCommandsConsumed();
      publishAllReplies();

      assertReplies(probe, start, approved, declined, other);
      assertOutcomes(approved, declined, noResponse, capturedNoResponse, other);
    }
  }

  private void assertReplies(
      PaymentCheckoutKafkaProbe probe,
      Map<TopicPartition, Long> start,
      UUID approved,
      UUID declined,
      UUID other) {
    var replies = probe.read(PaymentCheckoutKafkaProbe.REPLIES, start, 3);
    assertThat(replies).hasSize(3);
    Map<UUID, String> types =
        replies.stream()
            .collect(
                Collectors.toMap(
                    PaymentCheckoutAmountSelectionIT::sagaOf,
                    PaymentCheckoutAmountSelectionIT::typeOf));
    assertThat(types)
        .containsEntry(approved, "PaymentCaptured")
        .containsEntry(declined, "PaymentDeclined")
        .containsEntry(other, "PaymentCaptured");
  }

  private void assertOutcomes(
      UUID approved, UUID declined, UUID noResponse, UUID capturedNoResponse, UUID other) {
    assertThat(status(approved)).isEqualTo("CAPTURED");
    assertThat(status(declined)).isEqualTo("DECLINED");
    assertThat(status(noResponse)).isEqualTo("CAPTURE_UNCERTAIN");
    assertThat(charged(noResponse)).isTrue();
    assertThat(status(capturedNoResponse)).isEqualTo("CAPTURE_UNCERTAIN");
    assertThat(charged(capturedNoResponse)).isTrue();
    assertThat(status(other)).isEqualTo("CAPTURED");
    assertThat(movements(noResponse, "CAPTURE")).isZero();
    assertThat(movements(capturedNoResponse, "CAPTURE")).isEqualTo(1);
    assertThat(movementTotal(capturedNoResponse, "CAPTURE")).isEqualByComparingTo("40.00");
  }

  private static void send(PaymentCheckoutKafkaProbe probe, UUID saga, String total) {
    probe.sendCommand(
        saga.toString(), PaymentCheckoutFixtures.capture(saga, UUID.randomUUID(), total, "COP"));
  }

  private static UUID sagaOf(ConsumerRecord<String, byte[]> record) {
    return UUID.fromString(JSON.readTree(record.value()).path("sagaId").asText());
  }

  private static String typeOf(ConsumerRecord<String, byte[]> record) {
    return JSON.readTree(record.value()).path("type").asText();
  }
}
