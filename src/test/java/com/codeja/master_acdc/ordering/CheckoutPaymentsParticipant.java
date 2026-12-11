package com.codeja.master_acdc.ordering;

import com.codeja.master_acdc.ordering.CheckoutPaymentsLedger.Ledger;
import com.github.tomakehurst.wiremock.client.WireMock;
import java.io.IOException;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.TimeUnit;
import org.awaitility.Awaitility;
import org.awaitility.core.ConditionTimeoutException;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;

/**
 * Participante real de Pagos para los IT de raíz: prepara la base dedicada, fija la frontera del
 * grupo antes de arrancar el JAR y mide sus movimientos con el rol propietario. No es un bean de
 * Spring y nunca comparte contexto con la JVM de Failsafe.
 */
final class CheckoutPaymentsParticipant implements AutoCloseable {
  static final String DATABASE = "payments_checkout_it";
  static final String OWNER = "payments_checkout_it_owner";
  static final String GROUP = "payments-checkout";
  static final String COMMANDS_TOPIC = "payments.checkout-commands";
  static final int PARTITIONS = 6;
  // Lab S25: este participante sirve a los guardianes de la SAGA (CheckoutFailurePathsIT), que
  // repiten a propósito el cobro sin respuesta (40.00) para recorrer el camino de timeout. Con el
  // circuito real, esa avería sostenida lo abriría y el resto del lote saldría PaymentUnavailable:
  // otro camino, ya probado en PaymentGatewayResilienceIT. Aquí el circuito no llega a evaluarse
  // (10 000 llamadas mínimas, muy por encima del lote); retry, bulkhead y timeouts siguen siendo
  // los de producción. Va por JSON y no por variables de entorno, porque estas pasan las claves de
  // mapa a minúsculas ("paymentgateway").
  static final String GUARDIANS_RESILIENCE_JSON =
      "{\"resilience4j\":{\"circuitbreaker\":{\"instances\":{\"paymentGateway\":"
          + "{\"minimum-number-of-calls\":10000,\"sliding-window-size\":10000}}}}}";
  private static final String LOOPBACK = InetAddress.getLoopbackAddress().getHostAddress();
  private static final Logger LOG = LoggerFactory.getLogger(CheckoutPaymentsParticipant.class);
  private static final Duration STARTUP = Duration.ofSeconds(90);
  private static final Duration STOP = Duration.ofSeconds(30);

  record Database(String adminUrl, String adminUser, String adminPassword, String urlForOwner) {}

  record Connections(
      Database database,
      String bootstrapServers,
      String orderingUrl,
      String paymentGatewayUrl,
      String paymentGatewayJournalUrl) {}

  private final Path repositoryRoot;
  private final Connections connections;
  private final String resilienceJson;
  private final Path log = Path.of("target", "payments-checkout-it-" + UUID.randomUUID() + ".log");
  private final int port = freePort();
  private Process process;
  private CheckoutPaymentsLedger ledger;
  private boolean closed;

  CheckoutPaymentsParticipant(Path repositoryRoot, Connections connections) {
    this(repositoryRoot, connections, GUARDIANS_RESILIENCE_JSON);
  }

  CheckoutPaymentsParticipant(Path repositoryRoot, Connections connections, String resilienceJson) {
    this.repositoryRoot = repositoryRoot;
    this.connections = connections;
    this.resilienceJson = resilienceJson;
  }

  void start() {
    CheckoutPaymentsDatabase.recreate(connections);
    awaitGroupEmpty();
    CheckoutPaymentsDatabase.pinOffsets(
        connections.bootstrapServers(), COMMANDS_TOPIC, GROUP, PARTITIONS);
    process = launch(CheckoutPaymentsJar.validated(repositoryRoot));
    awaitHealth();
    awaitAssignments();
    ledger = new CheckoutPaymentsLedger(observer(), OWNER, gateway());
  }

  String paymentStatus(UUID saga) {
    return ledger.paymentStatus(saga);
  }

  boolean hasPayment(UUID saga) {
    return ledger.hasPayment(saga);
  }

  boolean hasTable(String table) {
    return ledger.hasTable(table);
  }

  long appliedMigrations() {
    return ledger.appliedMigrations();
  }

  long pendingReplies() {
    return ledger.pendingReplies();
  }

  Ledger movements(List<UUID> sagas) {
    return ledger.ledger(sagas);
  }

  /** Conexiones de Pagos retenidas en transacción: una llamada remota dentro del cobro las deja. */
  long idleInTransaction() {
    Long idle =
        observer()
            .queryForObject(
                """
                select count(*) from pg_stat_activity
                where datname = ? and state = 'idle in transaction'
                """,
                Long.class,
                DATABASE);
    return idle == null ? 0 : idle;
  }

  Path log() {
    return log;
  }

  boolean isClosed() {
    return closed && process != null && !process.isAlive();
  }

  @Override
  public void close() {
    if (closed) {
      return;
    }
    closed = true;
    drainReplies();
    stopProcess();
    awaitNoMembers();
  }

  private Process launch(Path jar) {
    Path java = CheckoutPaymentsJar.javaExecutable(Path.of(System.getProperty("java.home")));
    ProcessBuilder builder = new ProcessBuilder(CheckoutPaymentsJar.launchCommand(java, jar));
    Map<String, String> environment = builder.environment();
    environment.put("PAYMENTS_DB_URL", connections.database().urlForOwner());
    environment.put("PAYMENTS_DB_USER", OWNER);
    environment.put("PAYMENTS_DB_PASSWORD", connections.database().adminPassword());
    environment.put("SPRING_KAFKA_BOOTSTRAP_SERVERS", connections.bootstrapServers());
    environment.put("SHOP_SERVICES_ORDERING", connections.orderingUrl());
    environment.put("PAYMENTS_GATEWAY_URL", connections.paymentGatewayUrl());
    environment.put("SERVER_ADDRESS", LOOPBACK);
    environment.put("SERVER_PORT", Integer.toString(port));
    environment.put("PAYMENTS_CHECKOUT_RELAY_ENABLED", "true");
    environment.put("SPRING_APPLICATION_JSON", resilienceJson);
    builder.redirectErrorStream(true);
    try {
      Files.createDirectories(log.getParent());
      builder.redirectOutput(log.toFile());
      return builder.start();
    } catch (IOException failure) {
      throw new IllegalStateException("No pude arrancar payments-service; log: " + log, failure);
    }
  }

  private void awaitGroupEmpty() {
    try {
      Awaitility.await()
          .atMost(Duration.ofSeconds(30))
          .pollInterval(Duration.ofMillis(200))
          .until(
              () -> CheckoutPaymentsDatabase.members(connections.bootstrapServers(), GROUP) == 0);
    } catch (ConditionTimeoutException timeout) {
      throw new IllegalStateException(
          "El grupo " + GROUP + " aún tiene consumidores; no arranco otra sesión", timeout);
    }
  }

  private void awaitAssignments() {
    try {
      Awaitility.await()
          .atMost(STARTUP)
          .pollInterval(Duration.ofMillis(250))
          .ignoreExceptions()
          .until(
              () ->
                  CheckoutPaymentsDatabase.assignedPartitions(connections.bootstrapServers(), GROUP)
                      == PARTITIONS);
    } catch (ConditionTimeoutException timeout) {
      throw new IllegalStateException(
          GROUP + " no obtuvo las " + PARTITIONS + " particiones; log: " + log, timeout);
    }
  }

  private void awaitNoMembers() {
    try {
      Awaitility.await()
          .atMost(Duration.ofSeconds(60))
          .pollInterval(Duration.ofMillis(200))
          .until(
              () -> CheckoutPaymentsDatabase.members(connections.bootstrapServers(), GROUP) == 0);
    } catch (ConditionTimeoutException timeout) {
      throw new IllegalStateException(
          GROUP + " conserva miembros tras cerrar el proceso; log: " + log, timeout);
    }
  }

  private void awaitHealth() {
    URI health = URI.create("http://" + LOOPBACK + ":" + port + "/actuator/health");
    HttpRequest request =
        HttpRequest.newBuilder(health).timeout(Duration.ofSeconds(5)).GET().build();
    try (HttpClient client = HttpClient.newHttpClient()) {
      Awaitility.await()
          .atMost(STARTUP)
          .pollInterval(Duration.ofMillis(250))
          .ignoreExceptions()
          .until(
              () ->
                  process.isAlive()
                      && client.send(request, HttpResponse.BodyHandlers.discarding()).statusCode()
                          == 200);
    } catch (ConditionTimeoutException timeout) {
      throw new IllegalStateException(
          "payments-service no respondió en /actuator/health; log: " + log, timeout);
    }
  }

  private void drainReplies() {
    if (ledger == null) {
      return;
    }
    try {
      Awaitility.await()
          .atMost(Duration.ofSeconds(30))
          .pollInterval(Duration.ofMillis(200))
          .until(() -> pendingReplies() == 0);
    } catch (ConditionTimeoutException timeout) {
      LOG.warn("Pagos conserva respuestas sin publicar al cerrar; se cierra igualmente: {}", log);
    }
  }

  private void stopProcess() {
    if (process == null) {
      return;
    }
    process.destroy();
    try {
      if (!process.waitFor(STOP.toSeconds(), TimeUnit.SECONDS)) {
        process.destroyForcibly();
        if (!process.waitFor(10, TimeUnit.SECONDS)) {
          throw new IllegalStateException("El proceso de Pagos no termina; log: " + log);
        }
      }
    } catch (InterruptedException interrupted) {
      Thread.currentThread().interrupt();
      process.destroyForcibly();
      throw new IllegalStateException("Interrumpido al cerrar Pagos", interrupted);
    }
    if (process.isAlive()) {
      throw new IllegalStateException("El proceso de Pagos sigue vivo tras cerrarse; log: " + log);
    }
  }

  private WireMock gateway() {
    URI url = URI.create(connections.paymentGatewayJournalUrl());
    return new WireMock(url.getHost(), url.getPort());
  }

  private JdbcTemplate observer() {
    DriverManagerDataSource source = new DriverManagerDataSource();
    source.setDriverClassName("org.postgresql.Driver");
    source.setUrl(connections.database().urlForOwner());
    source.setUsername(OWNER);
    source.setPassword(connections.database().adminPassword());
    return new JdbcTemplate(source);
  }

  private static int freePort() {
    try (ServerSocket socket = new ServerSocket(0, 0, InetAddress.getByName(LOOPBACK))) {
      return socket.getLocalPort();
    } catch (IOException failure) {
      throw new IllegalStateException("No pude reservar un puerto libre", failure);
    }
  }
}
