package com.codeja.master_acdc.payments;

import static org.assertj.core.api.Assertions.assertThat;

import com.codeja.master_acdc.IntegrationTest;
import com.codeja.master_acdc.payments.infrastructure.adapters.out.messaging.PaymentRepliesKafkaRelay;
import com.github.tomakehurst.wiremock.stubbing.ServeEvent;
import io.github.resilience4j.circuitbreaker.CircuitBreakerRegistry;
import java.io.File;
import java.math.BigDecimal;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.time.OffsetDateTime;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.regex.Pattern;
import org.apache.kafka.clients.consumer.ConsumerRecord;
import org.awaitility.Awaitility;
import org.junit.jupiter.api.BeforeEach;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.JdbcTemplate;
import org.testcontainers.kafka.KafkaContainer;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/** Base de los IT del participante: sonda Kafka, relay determinista y consultas de estado. */
abstract class PaymentCheckoutITSupport extends IntegrationTest {
  protected static final Pattern UUID_PATTERN =
      Pattern.compile(
          "^[0-9a-fA-F]{8}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{12}$");
  protected static final JsonMapper JSON = JsonMapper.builder().build();

  @Autowired protected KafkaContainer kafka;
  @Autowired protected JdbcTemplate jdbc;
  @Autowired protected PaymentRepliesKafkaRelay relay;
  @Autowired protected CircuitBreakerRegistry circuitBreakers;

  @BeforeEach
  void load_payment_gateway_stubs() {
    circuitBreakers.circuitBreaker("paymentGateway").reset();
    wiremock().loadMappingsFrom(gatewayRoot());
  }

  protected PaymentCheckoutKafkaProbe probe() {
    return new PaymentCheckoutKafkaProbe(kafka.getBootstrapServers());
  }

  /** Publica el outbox pendiente; el relay no se ejecuta solo en tests. */
  protected void publishAllReplies() {
    Awaitility.await()
        .atMost(Duration.ofSeconds(30))
        .pollInterval(Duration.ofMillis(50))
        .until(
            () -> {
              relay.publishPending();
              return pendingReplies() == 0L;
            });
  }

  protected long pendingReplies() {
    return count("select count(*) from payments.checkout_reply_outbox where published_at is null");
  }

  protected long count(String sql, Object... arguments) {
    return jdbc.queryForObject(sql, Long.class, arguments);
  }

  protected String status(UUID sagaId) {
    return jdbc.queryForObject(
        "select status from payments.checkout_payment where id = ?", String.class, sagaId);
  }

  protected BigDecimal paymentTotal(UUID sagaId) {
    return jdbc.queryForObject(
        "select total from payments.checkout_payment where id = ?", BigDecimal.class, sagaId);
  }

  protected boolean charged(UUID sagaId) {
    return Boolean.TRUE.equals(
        jdbc.queryForObject(
            "select charged from payments.checkout_payment where id = ?", Boolean.class, sagaId));
  }

  protected boolean cancelledBeforeCapture(UUID sagaId) {
    return Boolean.TRUE.equals(
        jdbc.queryForObject(
            "select cancelled_before_capture from payments.checkout_payment where id = ?",
            Boolean.class,
            sagaId));
  }

  protected long movements(UUID sagaId, String operation) {
    return gatewayEvents(sagaId, operation).stream()
        .filter(PaymentCheckoutITSupport::movedMoney)
        .count();
  }

  protected BigDecimal movementTotal(UUID sagaId, String operation) {
    return gatewayEvents(sagaId, operation).stream()
        .filter(PaymentCheckoutITSupport::movedMoney)
        .map(event -> amount(event))
        .reduce(BigDecimal.ZERO, BigDecimal::add);
  }

  protected BigDecimal net(UUID sagaId) {
    return movementTotal(sagaId, "CAPTURE").subtract(movementTotal(sagaId, "REFUND"));
  }

  private List<ServeEvent> gatewayEvents(UUID sagaId, String operation) {
    boolean capture = "CAPTURE".equals(operation);
    String key = (capture ? "capture-" : "refund-") + sagaId;
    String path = capture ? "/payments" : "/payments/" + sagaId + "/refunds";
    // La pasarela es idempotente por clave: los reintentos del comando no son cargos nuevos.
    Map<String, ServeEvent> unique = new LinkedHashMap<>();
    for (ServeEvent event : wiremock().getServeEvents()) {
      if (key.equals(event.getRequest().getHeader("Idempotency-Key"))
          && "POST".equals(event.getRequest().getMethod().value())
          && path.equals(event.getRequest().getUrl())) {
        unique.putIfAbsent(key, event);
      }
    }
    return List.copyOf(unique.values());
  }

  private static boolean movedMoney(ServeEvent event) {
    return event.getResponse().getStatus() == 200 || event.getResponse().getFault() != null;
  }

  private static BigDecimal amount(ServeEvent event) {
    return new BigDecimal(
        JSON.readTree(event.getRequest().getBodyAsString()).path("amount").asText());
  }

  private static File gatewayRoot() {
    Path moduleRelative = Path.of("..", "docker", "payment-gateway-mock");
    return Files.isDirectory(moduleRelative)
        ? moduleRelative.toFile()
        : Path.of("docker", "payment-gateway-mock").toFile();
  }

  protected static void assertReply(
      ConsumerRecord<String, byte[]> record, String expectedType, UUID expectedSaga) {
    JsonNode message = JSON.readTree(record.value());
    assertThat(record.key()).isEqualTo(expectedSaga.toString());
    assertThat(message.path("type").asText()).isEqualTo(expectedType);
    assertThat(message.path("version").asInt()).isEqualTo(1);
    assertThat(message.path("sagaId").asText()).isEqualTo(expectedSaga.toString());
    assertThat(message.path("eventId").asText()).matches(UUID_PATTERN);
    assertThat(OffsetDateTime.parse(message.path("occurredAt").asText())).isNotNull();
    assertThat(message.path("payload").isObject()).isTrue();
    assertThat(message.path("payload").isEmpty()).isTrue();
  }

  protected static void assertNoReplyFor(
      List<ConsumerRecord<String, byte[]>> records, UUID sagaId) {
    assertThat(records)
        .noneMatch(
            record ->
                JSON.readTree(record.value()).path("sagaId").asText().equals(sagaId.toString()));
  }

  /** Verifica que el comando se procesó en la misma partición que un control posterior. */
  protected static void assertCommandConsumed(
      PaymentCheckoutKafkaProbe probe, int partition, UUID controlSaga, UUID controlOrder) {
    probe.sendCommand(
        partition,
        controlSaga.toString(),
        PaymentCheckoutFixtures.capture(controlSaga, controlOrder, "10.00", "EUR"));
  }
}
