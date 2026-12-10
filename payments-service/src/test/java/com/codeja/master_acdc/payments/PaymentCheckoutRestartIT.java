package com.codeja.master_acdc.payments;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;

import java.net.ServerSocket;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.file.Path;
import java.time.Duration;
import java.util.UUID;
import java.util.concurrent.TimeUnit;
import org.apache.kafka.clients.admin.Admin;
import org.awaitility.core.ConditionTimeoutException;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.kafka.config.KafkaListenerEndpointRegistry;
import org.springframework.kafka.core.KafkaAdmin;
import org.springframework.kafka.listener.MessageListenerContainer;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.containers.PostgreSQLContainer;
import tools.jackson.databind.json.JsonMapper;

class PaymentCheckoutRestartIT extends PaymentCheckoutITSupport {
  private static final String CHECKOUT_GROUP = "payments-checkout";
  private static final JsonMapper JSON = JsonMapper.builder().build();

  @Autowired private PostgreSQLContainer<?> postgres;

  @Autowired
  @Qualifier("wiremock") private GenericContainer<?> wiremock;

  @Autowired private KafkaListenerEndpointRegistry registry;
  @Autowired private KafkaAdmin kafkaAdmin;

  @Test
  @DisplayName("Reinicio conserva la idempotencia y la compensación")
  void should_keep_idempotence_and_compensation_when_service_restarts() throws Exception {
    UUID saga = UUID.randomUUID();
    UUID order = UUID.randomUUID();
    MessageListenerContainer listener = registry.getListenerContainer("paymentsCheckoutListener");
    stopParent(listener);
    try (PaymentCheckoutKafkaProbe probe = probe()) {
      var repliesStart = probe.endOffsets(PaymentCheckoutKafkaProbe.REPLIES);
      int port = freePort();
      runSilentCapture(probe, saga, order, port);
      runDuplicateAndRefund(probe, saga, order, port);

      publishAllReplies();
      var replies = probe.read(PaymentCheckoutKafkaProbe.REPLIES, repliesStart, 1);

      assertThat(replies).hasSize(1);
      assertReply(replies.get(0), "PaymentRefunded", saga);
      assertThat(replies)
          .noneMatch(
              reply ->
                  "PaymentCaptured".equals(JSON.readTree(reply.value()).path("type").asText()));
      assertThat(movements(saga, "CAPTURE")).isEqualTo(1);
      assertThat(movements(saga, "REFUND")).isEqualTo(1);
      assertThat(net(saga)).isEqualByComparingTo("0.00");
    } finally {
      restartParent(listener);
    }
  }

  private void runSilentCapture(PaymentCheckoutKafkaProbe probe, UUID saga, UUID order, int port)
      throws Exception {
    Process process = startService(port, "payment-checkout-restart-first");
    try {
      waitForHealth(port, process);
      probe.sendCommand(
          saga.toString(), PaymentCheckoutFixtures.capture(saga, order, "40.00", "EUR"));
      await()
          .atMost(Duration.ofSeconds(60))
          .until(() -> "CAPTURE_UNCERTAIN".equals(currentStatus(saga)) && charged(saga));
    } finally {
      stop(process);
    }
  }

  private void runDuplicateAndRefund(
      PaymentCheckoutKafkaProbe probe, UUID saga, UUID order, int port) throws Exception {
    Process process = startService(port, "payment-checkout-restart-second");
    try {
      waitForHealth(port, process);
      probe.sendCommand(
          saga.toString(), PaymentCheckoutFixtures.capture(saga, order, "40.00", "EUR"));
      probe.sendCommand(saga.toString(), PaymentCheckoutFixtures.refund(saga, order));
      await()
          .atMost(Duration.ofSeconds(60))
          .until(
              () ->
                  "REFUNDED".equals(currentStatus(saga))
                      && movements(saga, "CAPTURE") == 1
                      && movements(saga, "REFUND") == 1);
    } finally {
      stop(process);
    }
  }

  private void stopParent(MessageListenerContainer listener) {
    listener.stop();
    await().atMost(Duration.ofSeconds(30)).until(() -> !listener.isRunning());
  }

  private void restartParent(MessageListenerContainer listener) {
    if (!listener.isRunning()) {
      listener.start();
    }
    // El grupo puede tardar en expulsar a los hijos detenidos: no liberar el lock del test hasta
    // que el padre sea el único miembro y tenga las seis particiones asignadas.
    try (Admin admin = Admin.create(kafkaAdmin.getConfigurationProperties())) {
      await().atMost(Duration.ofSeconds(180)).until(() -> parentOwnsEveryPartition(admin));
    }
  }

  private static boolean parentOwnsEveryPartition(Admin admin) throws Exception {
    var group =
        admin
            .describeConsumerGroups(java.util.List.of(CHECKOUT_GROUP))
            .all()
            .get()
            .get(CHECKOUT_GROUP);
    return group.members().size() == 1
        && group.members().stream()
                .mapToInt(member -> member.assignment().topicPartitions().size())
                .sum()
            == 6;
  }

  private String currentStatus(UUID saga) {
    var statuses =
        jdbc.queryForList(
            "select status from payments.checkout_payment where id = ?", String.class, saga);
    return statuses.isEmpty() ? null : statuses.get(0);
  }

  private Process startService(int port, String name) throws java.io.IOException {
    Path log = Path.of("target", name + "-" + UUID.randomUUID() + ".log");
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
    builder
        .environment()
        .put(
            "PAYMENTS_GATEWAY_URL",
            "http://" + wiremock.getHost() + ":" + wiremock.getMappedPort(8080));
    builder.environment().put("SPRING_KAFKA_BOOTSTRAP_SERVERS", kafka.getBootstrapServers());
    builder.environment().put("PAYMENTS_CHECKOUT_RELAY_ENABLED", "false");
    builder.redirectErrorStream(true);
    builder.redirectOutput(log.toFile());
    return builder.start();
  }

  private static int freePort() throws java.io.IOException {
    try (var socket = new ServerSocket(0)) {
      return socket.getLocalPort();
    }
  }

  private static void waitForHealth(int port, Process process) {
    URI base = URI.create("http://localhost:" + port);
    HttpRequest health = HttpRequest.newBuilder(base.resolve("/actuator/health")).GET().build();
    try (HttpClient client = HttpClient.newHttpClient()) {
      await()
          .atMost(Duration.ofSeconds(60))
          .ignoreExceptions()
          .until(
              () ->
                  process.isAlive()
                      && client.send(health, HttpResponse.BodyHandlers.discarding()).statusCode()
                          == 200);
    } catch (ConditionTimeoutException failure) {
      process.destroyForcibly();
      throw new AssertionError("Payment service startup timed out", failure);
    }
  }

  private static void stop(Process process) throws InterruptedException {
    process.destroy();
    if (!process.waitFor(10, TimeUnit.SECONDS)) {
      process.destroyForcibly();
    }
  }
}
