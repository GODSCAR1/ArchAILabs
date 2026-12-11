package com.codeja.master_acdc.ordering;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import eu.rekawek.toxiproxy.model.ToxicDirection;
import java.io.IOException;
import java.nio.file.Files;
import java.time.Duration;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import org.awaitility.Awaitility;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/** Fallos de red reales entre el participante de Pagos y la pasarela (paso 8 del lab S25). */
class CheckoutPaymentsToxiproxyIT extends CheckoutPaymentsToxiproxySupport {
  private static final Duration BUDGET = Duration.ofSeconds(12);
  private static final Duration FAST_FAILURE = Duration.ofSeconds(15);
  private static final Set<String> RESOLVED =
      Set.of("CAPTURED", "UNAVAILABLE", "CAPTURE_UNCERTAIN");
  private static final String OPENED = "circuit-breaker paymentGateway state CLOSED -> OPEN";

  @Test
  @DisplayName("La pasarela lenta se rinde dentro del presupuesto")
  void should_give_up_within_the_budget_when_the_gateway_is_slow() throws Exception {
    proxy().toxics().latency("latency", ToxicDirection.DOWNSTREAM, 30_000);
    openParticipant();
    UUID order = create(product);
    awaitOrderProjections();

    long started = System.nanoTime();
    UUID saga = UUID.randomUUID();
    sendPaymentCommand(CheckoutKafka.captureCommand(saga, UUID.randomUUID(), "10.00"), saga);
    awaitPaymentStatus(saga, "CAPTURE_UNCERTAIN");
    Duration elapsed = Duration.ofNanos(System.nanoTime() - started);

    assertThat(elapsed).as("presupuesto de 3 x 2,5 s + esperas").isLessThan(BUDGET);
    assertThat(participant.idleInTransaction()).isZero();
    mvc.perform(get("/api/orders/" + order).header("Authorization", "Bearer " + bearer))
        .andExpect(status().isOk());
  }

  @Test
  @DisplayName("La pasarela caída abre el circuito y falla rápido sin cargo")
  void should_open_the_circuit_and_fail_fast_without_charge_when_the_gateway_is_down()
      throws Exception {
    openParticipant();
    proxy().disable();
    UUID saga = create(product);
    awaitPaymentCommandQueued(saga);
    openCircuit();

    long started = System.nanoTime();
    checkoutRelay.publishPending();
    awaitFailed(saga);
    Duration elapsed = Duration.ofNanos(System.nanoTime() - started);
    drain();

    assertThat(elapsed).as("fallo rápido, no el plazo del cobro").isLessThan(FAST_FAILURE);
    assertThat(sagaState(saga)).isEqualTo("FAILED");
    assertThat(sagaReason(saga)).isEqualTo("PAYMENT_GATEWAY_UNAVAILABLE");
    assertThat(orderStatus(saga)).isEqualTo("REJECTED");
    assertThat(available(product)).isEqualTo(10);
    assertThat(participant.movements(List.of(saga)).captured(saga).amount())
        .isEqualByComparingTo("0.00");
    assertThat(participant.movements(List.of(saga)).captured(saga).count()).isZero();
  }

  @Test
  @DisplayName("Recuperación tras restablecer la red")
  void should_recover_without_restart_when_the_network_is_restored() throws Exception {
    openParticipant();
    proxy().disable();
    openCircuit();
    proxy().enable();

    Awaitility.await()
        .atMost(Duration.ofSeconds(20))
        .pollInterval(Duration.ofSeconds(1))
        .alias("recuperación del circuito de la pasarela")
        .until(this::aCaptureSucceeds);

    UUID saga = UUID.randomUUID();
    sendPaymentCommand(CheckoutKafka.captureCommand(saga, UUID.randomUUID(), "10.00"), saga);
    awaitPaymentStatus(saga, "CAPTURED");

    assertThat(participant.movements(List.of(saga)).captured(saga).amount())
        .isEqualByComparingTo("10.00");
    assertThat(participant.isClosed()).isFalse();
  }

  /** Publica la reserva y su respuesta hasta dejar el cobro encolado, sin publicarlo todavía. */
  private void awaitPaymentCommandQueued(UUID saga) {
    checkoutRelay.publishPending();
    Awaitility.await()
        .atMost(CHECKOUT)
        .pollInterval(Duration.ofMillis(100))
        .alias("respuesta de stock pendiente")
        .until(() -> pendingReplies() > 0);
    inventoryRelay.publishPending();
    Awaitility.await()
        .atMost(CHECKOUT)
        .pollInterval(Duration.ofMillis(100))
        .alias("cobro encolado de " + saga)
        .until(() -> commands(CheckoutPaymentsParticipant.COMMANDS_TOPIC, saga) == 1);
  }

  /** Abre el circuito con fallos inmediatos de conexión hasta verlo en el log del participante. */
  private void openCircuit() throws IOException {
    for (int attempt = 0; attempt < 3 && !logContains(OPENED); attempt++) {
      captureThroughBrokenGateway();
    }
    Awaitility.await()
        .atMost(Duration.ofSeconds(15))
        .pollInterval(Duration.ofMillis(100))
        .alias("apertura del circuito en el log de Pagos")
        .until(() -> logContains(OPENED));
  }

  private void captureThroughBrokenGateway() {
    UUID saga = UUID.randomUUID();
    sendPaymentCommand(CheckoutKafka.captureCommand(saga, UUID.randomUUID(), "10.00"), saga);
    Awaitility.await()
        .atMost(Duration.ofSeconds(30))
        .pollInterval(Duration.ofMillis(100))
        .until(() -> RESOLVED.contains(participant.paymentStatus(saga)));
  }

  private boolean aCaptureSucceeds() {
    UUID saga = UUID.randomUUID();
    sendPaymentCommand(CheckoutKafka.captureCommand(saga, UUID.randomUUID(), "10.00"), saga);
    Awaitility.await()
        .atMost(Duration.ofSeconds(5))
        .pollInterval(Duration.ofMillis(100))
        .until(() -> RESOLVED.contains(participant.paymentStatus(saga)));
    return "CAPTURED".equals(participant.paymentStatus(saga));
  }

  private void awaitFailed(UUID saga) {
    Awaitility.await()
        .atMost(CHECKOUT)
        .pollInterval(Duration.ofMillis(100))
        .alias("checkout de " + saga)
        .until(
            () -> {
              checkoutRelay.publishPending();
              inventoryRelay.publishPending();
              billingRelay.publishPending();
              return "FAILED".equals(sagaState(saga));
            });
  }

  private boolean logContains(String line) throws IOException {
    return Files.readString(participant.log()).contains(line);
  }
}
