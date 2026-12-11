package com.codeja.master_acdc.payments;

import static com.github.tomakehurst.wiremock.client.WireMock.aResponse;
import static com.github.tomakehurst.wiremock.client.WireMock.post;
import static com.github.tomakehurst.wiremock.client.WireMock.urlEqualTo;
import static org.assertj.core.api.Assertions.assertThat;

import com.codeja.master_acdc.IntegrationTest;
import com.codeja.master_acdc.payments.domain.model.CaptureOutcome;
import com.codeja.master_acdc.payments.domain.port.PaymentGateway;
import com.github.tomakehurst.wiremock.stubbing.Scenario;
import io.github.resilience4j.bulkhead.Bulkhead;
import io.github.resilience4j.bulkhead.BulkheadRegistry;
import io.github.resilience4j.circuitbreaker.CircuitBreaker;
import io.github.resilience4j.circuitbreaker.CircuitBreakerRegistry;
import java.math.BigDecimal;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import org.awaitility.Awaitility;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;

/** Escenarios de la cadena retry + circuito + bulkhead contra WireMock (paso 8 del lab S25). */
class PaymentGatewayResilienceIT extends IntegrationTest {
  private static final String KEY_PREFIX = "capture-";
  private static final BigDecimal TOTAL = new BigDecimal("10.00");
  private static final String CURRENCY = "COP";

  @Autowired private PaymentGateway gateway;
  @Autowired private CircuitBreakerRegistry circuitBreakers;
  @Autowired private BulkheadRegistry bulkheads;

  @BeforeEach
  @AfterEach
  void reset_circuit() {
    circuitBreakers.circuitBreaker("paymentGateway").reset();
  }

  @Test
  @DisplayName("Fallo transitorio de la pasarela (503 y después 200)")
  void should_retry_with_the_same_key_when_gateway_fails_once() {
    UUID saga = UUID.randomUUID();
    stubFirstFailureThenApproval();

    CaptureOutcome outcome = gateway.capture(saga, TOTAL, CURRENCY);

    assertThat(outcome).isEqualTo(CaptureOutcome.APPROVED);
    assertThat(captureKeys(saga)).hasSize(2).containsOnly(KEY_PREFIX + saga);
  }

  @Test
  @DisplayName("Pasarela caída abre el circuito")
  void should_open_circuit_when_gateway_is_down() {
    UUID saga = UUID.randomUUID();
    wiremock().register(post(urlEqualTo("/payments")).willReturn(aResponse().withStatus(503)));
    for (int attempt = 0; attempt < 10; attempt++) {
      gateway.capture(UUID.randomUUID(), TOTAL, CURRENCY);
      if (circuitBreaker().getState() == CircuitBreaker.State.OPEN) {
        break;
      }
    }
    assertThat(circuitBreaker().getState()).isEqualTo(CircuitBreaker.State.OPEN);

    long started = System.nanoTime();
    CaptureOutcome outcome = gateway.capture(saga, TOTAL, CURRENCY);
    Duration elapsed = Duration.ofNanos(System.nanoTime() - started);

    assertThat(outcome).isEqualTo(CaptureOutcome.GATEWAY_UNAVAILABLE);
    assertThat(captureKeys(saga)).isEmpty();
    assertThat(elapsed).isLessThan(Duration.ofMillis(100));
  }

  @Test
  @DisplayName("La pasarela lenta falla dentro del presupuesto")
  void should_fail_within_budget_when_gateway_is_slow() {
    wiremock()
        .register(
            post(urlEqualTo("/payments"))
                .willReturn(aResponse().withStatus(200).withFixedDelay(30_000)));

    long started = System.nanoTime();
    CaptureOutcome outcome = gateway.capture(UUID.randomUUID(), TOTAL, CURRENCY);
    Duration elapsed = Duration.ofNanos(System.nanoTime() - started);

    assertThat(outcome).isEqualTo(CaptureOutcome.CAPTURED_NO_RESPONSE);
    assertThat(elapsed).isLessThan(Duration.ofSeconds(12));
  }

  @Test
  @DisplayName("Recuperación tras el plazo de espera en abierto")
  void should_recover_without_restart_when_open_window_elapses() {
    wiremock().register(post(urlEqualTo("/payments")).willReturn(aResponse().withStatus(503)));
    for (int attempt = 0; attempt < 10; attempt++) {
      gateway.capture(UUID.randomUUID(), TOTAL, CURRENCY);
      if (circuitBreaker().getState() == CircuitBreaker.State.OPEN) {
        break;
      }
    }
    assertThat(circuitBreaker().getState()).isEqualTo(CircuitBreaker.State.OPEN);
    wiremock().resetMappings();
    wiremock()
        .register(
            post(urlEqualTo("/payments"))
                .willReturn(
                    aResponse()
                        .withStatus(200)
                        .withHeader("Content-Type", "application/json")
                        .withBody("{\"status\":\"approved\"}")));

    Awaitility.await()
        .atMost(Duration.ofSeconds(3))
        .pollInterval(Duration.ofMillis(50))
        .until(
            () -> gateway.capture(UUID.randomUUID(), TOTAL, CURRENCY) == CaptureOutcome.APPROVED);
    for (int attempt = 0; attempt < 2; attempt++) {
      assertThat(gateway.capture(UUID.randomUUID(), TOTAL, CURRENCY))
          .isEqualTo(CaptureOutcome.APPROVED);
    }

    assertThat(circuitBreaker().getState()).isEqualTo(CircuitBreaker.State.CLOSED);
  }

  @Test
  @DisplayName("La tarjeta rechazada no se reintenta")
  void should_not_retry_or_open_circuit_when_gateway_declines() {
    wiremock().register(post(urlEqualTo("/payments")).willReturn(aResponse().withStatus(400)));

    for (int payment = 0; payment < 50; payment++) {
      assertThat(gateway.capture(UUID.randomUUID(), TOTAL, CURRENCY))
          .isEqualTo(CaptureOutcome.DECLINED);
    }

    assertThat(requests()).isEqualTo(50);
    assertThat(circuitBreaker().getState()).isEqualTo(CircuitBreaker.State.CLOSED);
  }

  @Test
  @DisplayName("Veinticinco pagos simultáneos con la pasarela lenta")
  void should_limit_concurrency_when_twenty_five_payments_are_simultaneous() throws Exception {
    wiremock()
        .register(
            post(urlEqualTo("/payments"))
                .willReturn(
                    aResponse()
                        .withStatus(200)
                        .withHeader("Content-Type", "application/json")
                        .withBody("{\"status\":\"approved\"}")
                        .withFixedDelay(300)));
    CountDownLatch start = new CountDownLatch(1);
    List<Future<CaptureOutcome>> results = new ArrayList<>();
    try (ExecutorService executor = Executors.newFixedThreadPool(25)) {
      for (int payment = 0; payment < 25; payment++) {
        results.add(
            executor.submit(
                () -> {
                  start.await();
                  return gateway.capture(UUID.randomUUID(), TOTAL, CURRENCY);
                }));
      }
      start.countDown();
      List<CaptureOutcome> outcomes = new ArrayList<>();
      for (Future<CaptureOutcome> result : results) {
        outcomes.add(result.get());
      }

      assertThat(outcomes).filteredOn(CaptureOutcome.APPROVED::equals).hasSize(20);
      assertThat(outcomes).filteredOn(CaptureOutcome.CAPACITY_EXCEEDED::equals).hasSize(5);
      assertThat(requests()).isEqualTo(20);
      assertThat(circuitBreaker().getState()).isEqualTo(CircuitBreaker.State.CLOSED);
    }
  }

  @Test
  @DisplayName("Agotados los reintentos con la petición enviada")
  void should_report_uncertain_when_every_retry_fails_after_sending() {
    UUID saga = UUID.randomUUID();
    wiremock().register(post(urlEqualTo("/payments")).willReturn(aResponse().withStatus(503)));

    CaptureOutcome outcome = gateway.capture(saga, TOTAL, CURRENCY);

    assertThat(outcome).isEqualTo(CaptureOutcome.CAPTURED_NO_RESPONSE);
    assertThat(outcome).isNotEqualTo(CaptureOutcome.NO_RESPONSE);
    assertThat(captureKeys(saga)).hasSize(3).containsOnly(KEY_PREFIX + saga);
  }

  @Test
  @DisplayName("Circuito abierto no cobra")
  void should_not_charge_when_circuit_is_open() {
    UUID saga = UUID.randomUUID();
    circuitBreakers.circuitBreaker("paymentGateway").transitionToForcedOpenState();

    CaptureOutcome outcome = gateway.capture(saga, TOTAL, CURRENCY);

    assertThat(outcome).isEqualTo(CaptureOutcome.GATEWAY_UNAVAILABLE);
    assertThat(captureKeys(saga)).isEmpty();
    assertThat(requests()).isZero();
  }

  @Test
  @DisplayName("Capacidad excedida no cobra")
  void should_not_charge_when_bulkhead_is_full() {
    UUID saga = UUID.randomUUID();
    Bulkhead bulkhead = bulkheads.bulkhead("paymentGateway");
    int held = 0;
    try {
      while (bulkhead.tryAcquirePermission()) {
        held++;
      }

      CaptureOutcome outcome = gateway.capture(saga, TOTAL, CURRENCY);

      assertThat(outcome).isEqualTo(CaptureOutcome.CAPACITY_EXCEEDED);
      assertThat(captureKeys(saga)).isEmpty();
      assertThat(requests()).isZero();
    } finally {
      for (int permit = 0; permit < held; permit++) {
        bulkhead.releasePermission();
      }
    }
  }

  @Test
  @DisplayName("Primer intento más lento que el timeout y segundo 200")
  void should_charge_once_when_first_attempt_exceeds_the_timeout() {
    UUID saga = UUID.randomUUID();
    wiremock()
        .register(
            post(urlEqualTo("/payments"))
                .inScenario("slow-then-approved")
                .whenScenarioStateIs(Scenario.STARTED)
                .willReturn(aResponse().withStatus(200).withFixedDelay(2_500))
                .willSetStateTo("approved"));
    wiremock()
        .register(
            post(urlEqualTo("/payments"))
                .inScenario("slow-then-approved")
                .whenScenarioStateIs("approved")
                .willReturn(
                    aResponse()
                        .withStatus(200)
                        .withHeader("Content-Type", "application/json")
                        .withBody("{\"status\":\"approved\"}")));

    CaptureOutcome outcome = gateway.capture(saga, TOTAL, CURRENCY);

    assertThat(outcome).isEqualTo(CaptureOutcome.APPROVED);
    assertThat(captureKeys(saga)).isNotEmpty().containsOnly(KEY_PREFIX + saga);
  }

  private void stubFirstFailureThenApproval() {
    wiremock()
        .register(
            post(urlEqualTo("/payments"))
                .inScenario("transient")
                .whenScenarioStateIs(Scenario.STARTED)
                .willReturn(aResponse().withStatus(503))
                .willSetStateTo("recovered"));
    wiremock()
        .register(
            post(urlEqualTo("/payments"))
                .inScenario("transient")
                .whenScenarioStateIs("recovered")
                .willReturn(
                    aResponse()
                        .withStatus(200)
                        .withHeader("Content-Type", "application/json")
                        .withBody("{\"status\":\"approved\"}")));
  }

  private List<String> captureKeys(UUID saga) {
    return wiremock().getServeEvents().stream()
        .map(event -> event.getRequest().getHeader("Idempotency-Key"))
        .filter(key -> key != null && key.startsWith(KEY_PREFIX))
        .filter(key -> key.equals(KEY_PREFIX + saga))
        .toList();
  }

  private int requests() {
    return wiremock().getServeEvents().size();
  }

  private CircuitBreaker circuitBreaker() {
    return circuitBreakers.circuitBreaker("paymentGateway");
  }
}
