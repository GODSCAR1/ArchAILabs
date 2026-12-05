package com.codeja.master_acdc;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;

import java.net.ServerSocket;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.UUID;
import java.util.concurrent.TimeUnit;
import org.awaitility.core.ConditionTimeoutException;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.jdbc.core.JdbcTemplate;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.kafka.KafkaContainer;

class PaymentRestartIT extends IntegrationTest {
  @Autowired private PostgreSQLContainer<?> postgres;

  @Autowired private KafkaContainer kafka;

  @Autowired
  @Qualifier("wiremock") private GenericContainer<?> wiremock;

  @Autowired private JdbcTemplate jdbc;

  @Test
  @DisplayName("La autorización sobrevive al reinicio del servicio")
  void should_replay_authorization_when_service_restarts() throws Exception {
    int port;
    try (var socket = new ServerSocket(0)) {
      port = socket.getLocalPort();
    }
    String bearer = TestTokens.issue(UUID.randomUUID().toString(), "CUSTOMER");
    String first = runOnce(port, bearer);
    String second = runOnce(port, bearer);
    assertThat(first).isEqualTo(second).contains("AUTHORIZED");
    assertThat(
            jdbc.queryForObject(
                """
                SELECT count(*) FROM payments.authorizations
                """,
                Long.class))
        .isEqualTo(1);
  }

  private String runOnce(int port, String bearer) throws Exception {
    Path log = Path.of("target", "payment-restart-" + UUID.randomUUID() + ".log");
    Process process = startService(port, log);
    try (HttpClient client = HttpClient.newHttpClient()) {
      URI base = URI.create("http://localhost:" + port);
      HttpRequest health = HttpRequest.newBuilder(base.resolve("/actuator/health")).GET().build();
      try {
        await()
            .atMost(Duration.ofSeconds(60))
            .ignoreExceptions()
            .until(
                () ->
                    process.isAlive()
                        && client.send(health, HttpResponse.BodyHandlers.discarding()).statusCode()
                            == 200);
      } catch (ConditionTimeoutException failure) {
        throw new AssertionError(
            "Payment service startup timed out; log: " + log + "\n" + tail(log), failure);
      }
      HttpRequest request =
          HttpRequest.newBuilder(base.resolve("/api/payments/authorizations"))
              .header("Authorization", "Bearer " + bearer)
              .header("Idempotency-Key", "restart-test")
              .header("Content-Type", "application/json")
              .POST(HttpRequest.BodyPublishers.ofString("{\"amount\":1,\"currency\":\"COP\"}"))
              .build();
      HttpResponse<String> response = client.send(request, HttpResponse.BodyHandlers.ofString());
      assertThat(response.statusCode()).isEqualTo(200);
      return response.body();
    } finally {
      process.destroy();
      if (!process.waitFor(10, TimeUnit.SECONDS)) {
        process.destroyForcibly();
      }
    }
  }

  private String tail(Path log) throws java.io.IOException {
    try (var lines = Files.lines(log, StandardCharsets.UTF_8)) {
      var all = lines.toList();
      return String.join("\n", all.subList(Math.max(0, all.size() - 40), all.size()));
    }
  }

  private Process startService(int port, Path log) throws java.io.IOException {
    Path java = Path.of(System.getProperty("java.home"), "bin", "java");
    ProcessBuilder builder =
        new ProcessBuilder(
            java.toString(),
            "-jar",
            "target/payments-service-0.0.1-SNAPSHOT.jar",
            "--server.port=" + port);
    builder.environment().put("PAYMENTS_DB_URL", postgres.getJdbcUrl());
    builder.environment().put("PAYMENTS_DB_USER", postgres.getUsername());
    builder.environment().put("PAYMENTS_DB_PASSWORD", postgres.getPassword());
    builder
        .environment()
        .put(
            "SHOP_SERVICES_ORDERING",
            "http://" + wiremock.getHost() + ":" + wiremock.getMappedPort(8080));
    // Lab S22: el proceso hijo no compite con el participante del contexto de test.
    builder.environment().put("SPRING_KAFKA_BOOTSTRAP_SERVERS", kafka.getBootstrapServers());
    builder.environment().put("SPRING_KAFKA_LISTENER_AUTO_STARTUP", "false");
    builder.environment().put("PAYMENTS_CHECKOUT_RELAY_ENABLED", "false");
    builder.redirectErrorStream(true);
    builder.redirectOutput(log.toFile());
    return builder.start();
  }
}
