package com.codeja.master_acdc.ordering;

import java.nio.file.Path;
import java.time.Duration;
import java.util.UUID;
import org.awaitility.Awaitility;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Qualifier;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.containers.PostgreSQLContainer;

/**
 * Ciclo de vida del participante real de Pagos en los IT de raíz. El proceso se cierra siempre, con
 * el cuerpo en verde o en rojo, y las conexiones salen de los beans existentes.
 */
abstract class CheckoutPaymentsSupport extends CheckoutTimeoutSupport {
  private static final Duration PAYMENT_STATE_TIMEOUT = Duration.ofSeconds(60);

  @Autowired PostgreSQLContainer<?> postgres;

  @Autowired
  @Qualifier("wiremock") GenericContainer<?> wiremockContainer;

  CheckoutPaymentsParticipant participant;

  @BeforeEach
  void load_payment_gateway_stubs() {
    wiremock().loadMappingsFrom(Path.of("docker", "payment-gateway-mock").toFile());
  }

  @AfterEach
  void close_payments_participant() {
    if (participant != null) {
      participant.close();
      participant = null;
    }
  }

  CheckoutPaymentsParticipant openParticipant() {
    participant =
        new CheckoutPaymentsParticipant(Path.of(""), connections(), resilienceApplicationJson());
    participant.start();
    return participant;
  }

  /** URL de llamada del participante; por defecto, la pasarela simulada directa. */
  protected String paymentGatewayUrl() {
    return wireMockUrl();
  }

  /** URL del diario del oráculo: siempre directa, aunque la llamada pase por un proxy. */
  protected String paymentGatewayJournalUrl() {
    return wireMockUrl();
  }

  /** Sobrescritura de resiliencia del JAR hijo; por defecto, la de los guardianes de la SAGA. */
  protected String resilienceApplicationJson() {
    return CheckoutPaymentsParticipant.GUARDIANS_RESILIENCE_JSON;
  }

  void sendPaymentCommand(String json, UUID saga) {
    kafkaClient().send(CheckoutPaymentsParticipant.COMMANDS_TOPIC, saga.toString(), json);
  }

  void awaitPaymentStatus(UUID saga, String expected) {
    Awaitility.await()
        .atMost(PAYMENT_STATE_TIMEOUT)
        .pollInterval(Duration.ofMillis(100))
        .until(() -> expected.equals(participant.paymentStatus(saga)));
  }

  private CheckoutPaymentsParticipant.Connections connections() {
    CheckoutPaymentsParticipant.Database database =
        new CheckoutPaymentsParticipant.Database(
            postgres.getJdbcUrl(),
            postgres.getUsername(),
            postgres.getPassword(),
            "jdbc:postgresql://"
                + postgres.getHost()
                + ":"
                + postgres.getMappedPort(5432)
                + "/"
                + CheckoutPaymentsParticipant.DATABASE);
    return new CheckoutPaymentsParticipant.Connections(
        database,
        kafka.getBootstrapServers(),
        wireMockUrl(),
        paymentGatewayUrl(),
        paymentGatewayJournalUrl());
  }

  private String wireMockUrl() {
    return "http://" + wiremockContainer.getHost() + ":" + wiremockContainer.getMappedPort(8080);
  }
}
