package com.codeja.master_acdc.ordering;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.assertj.core.api.Assertions.fail;

import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

class CheckoutPaymentsParticipantIT extends CheckoutPaymentsSupport {

  @Test
  @DisplayName("El participante real migra, excluye históricos y mide un CAPTURE tras la frontera")
  void should_capture_after_the_boundary_when_the_participant_starts() {
    UUID historic = UUID.randomUUID();
    sendPaymentCommand(
        CheckoutKafka.captureCommand(historic, UUID.randomUUID(), "40.00"), historic);

    CheckoutPaymentsParticipant session = openParticipant();
    try (session) {
      assertThat(session.hasTable("checkout_payment")).isTrue();
      assertThat(session.hasTable("fake_gateway_operation")).isTrue();
      assertThat(session.appliedMigrations()).isGreaterThanOrEqualTo(2);

      UUID saga = UUID.randomUUID();
      UUID order = UUID.randomUUID();
      sendPaymentCommand(CheckoutKafka.captureCommand(saga, order, "40.00"), saga);
      awaitPaymentStatus(saga, "CAPTURE_UNCERTAIN");

      var captured = session.movements(List.of(saga));
      assertThat(captured.captured(saga).amount()).isEqualByComparingTo("40.00");
      assertThat(captured.captured(saga).count()).isEqualTo(1);
      assertThat(captured.refunded(saga).amount()).isEqualByComparingTo("0.00");
      assertThat(session.pendingReplies()).isZero();
      assertThat(session.hasPayment(historic)).isFalse();

      sendPaymentCommand(CheckoutKafka.refundCommand(saga, order), saga);
      awaitPaymentStatus(saga, "REFUNDED");

      var refunded = session.movements(List.of(saga));
      assertThat(refunded.captured(saga).amount()).isEqualByComparingTo("40.00");
      assertThat(refunded.refunded(saga).amount()).isEqualByComparingTo("40.00");
      assertThat(refunded.net(saga)).isEqualByComparingTo("0.00");
    }
    assertThat(session.isClosed()).isTrue();
  }

  @Test
  @DisplayName("El participante se cierra aunque el cuerpo falle")
  void should_close_the_process_when_the_body_fails() {
    CheckoutPaymentsParticipant session = openParticipant();

    assertThatThrownBy(
            () -> {
              try (session) {
                assertThat(session.hasTable("checkout_payment")).isTrue();
                fail("fallo esperado del cuerpo");
              }
            })
        .isInstanceOf(AssertionError.class)
        .hasMessageContaining("fallo esperado del cuerpo");

    assertThat(session.isClosed()).isTrue();
    assertThat(CheckoutPaymentsDatabase.members(kafka.getBootstrapServers(), "payments-checkout"))
        .isZero();
  }
}
