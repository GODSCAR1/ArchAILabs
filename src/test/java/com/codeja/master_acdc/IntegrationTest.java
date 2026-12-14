package com.codeja.master_acdc;

import com.codeja.master_acdc.billing.infrastructure.adapters.out.messaging.BillingCheckoutKafkaRelay;
import com.codeja.master_acdc.identity.SqlCapture;
import com.codeja.master_acdc.identity.domain.port.UserAccounts;
import com.codeja.master_acdc.identity.domain.port.UserSummaryQuery;
import com.codeja.master_acdc.identity.infrastructure.adapters.out.redis.RedisSessionVersions;
import com.codeja.master_acdc.inventory.api.InventoryFacade;
import com.codeja.master_acdc.inventory.domain.port.StockReservationRepository;
import com.codeja.master_acdc.inventory.infrastructure.adapters.out.messaging.InventoryCheckoutKafkaRelay;
import com.codeja.master_acdc.ordering.OrderReadModelFixtures;
import com.codeja.master_acdc.ordering.api.CurrentOrderActor;
import com.codeja.master_acdc.ordering.application.port.OrderSummaryQuery;
import com.codeja.master_acdc.ordering.application.port.ProjectDailySales;
import com.codeja.master_acdc.ordering.application.port.ProjectOrderDetail;
import com.codeja.master_acdc.ordering.application.port.ProjectOrderSummary;
import com.codeja.master_acdc.ordering.domain.port.CheckoutSagaStore;
import com.codeja.master_acdc.ordering.domain.port.EnqueueCheckoutCommands;
import com.codeja.master_acdc.ordering.domain.port.OrderRepository;
import com.codeja.master_acdc.ordering.domain.port.PublishOrderEvents;
import com.codeja.master_acdc.ordering.infrastructure.adapters.in.projection.LegacyOrderProjectionPass;
import com.codeja.master_acdc.ordering.infrastructure.adapters.out.messaging.CheckoutCommandKafkaRelay;
import com.codeja.master_acdc.ordering.infrastructure.adapters.out.messaging.OutboxKafkaRelay;
import com.github.tomakehurst.wiremock.client.WireMock;
import io.github.resilience4j.circuitbreaker.CircuitBreaker;
import io.github.resilience4j.circuitbreaker.CircuitBreakerRegistry;
import java.time.Clock;
import java.time.Duration;
import java.util.Arrays;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ExecutionException;
import java.util.stream.Collectors;
import org.apache.kafka.clients.admin.Admin;
import org.apache.kafka.clients.admin.OffsetSpec;
import org.apache.kafka.clients.consumer.OffsetAndMetadata;
import org.apache.kafka.common.TopicPartition;
import org.apache.kafka.common.errors.GroupIdNotFoundException;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.parallel.ResourceLock;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.boot.micrometer.metrics.test.autoconfigure.AutoConfigureMetrics;
import org.springframework.boot.micrometer.tracing.test.autoconfigure.AutoConfigureTracing;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.annotation.Import;
import org.springframework.dao.DataAccessException;
import org.springframework.data.mongodb.core.MongoTemplate;
import org.springframework.data.mongodb.core.query.Query;
import org.springframework.data.redis.core.RedisCallback;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.kafka.core.KafkaAdmin;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean;
import org.testcontainers.containers.GenericContainer;

/**
 * Base común de integración. Las subclases no añaden configuración de contexto, propiedades,
 * imports ni mocks: cualquier diferencia crea otro contexto y otro juego de contenedores.
 *
 * <p>Los spies envuelven los beans reales y, sin stub, se comportan como ellos; Mockito los
 * restablece después de cada test. No sustituyen lo que se prueba: los tokens usan el emisor y el
 * verificador reales con la clave efímera de {@link GlobalIdentityTestExtension}.
 */
// Lab S26: en los tests Boot no configura métricas ni trazado por defecto. Sin endpoints OTLP
// (solo los pone el compose) no se exporta nada a la red.
@AutoConfigureMetrics
@AutoConfigureTracing
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@AutoConfigureMockMvc
@ActiveProfiles("test")
@Import({TestcontainersConfiguration.class, IntegrationTestBeans.class})
@ResourceLock(IntegrationTest.INTEGRATION_STORES)
public abstract class IntegrationTest {
  // La limpieza de cada test vacía los almacenes compartidos por todas las subclases.
  static final String INTEGRATION_STORES = "integration-stores";
  // Lab S24 paso 9: las proyecciones de ordering consumen el topic con un grupo cada una.
  private static final String ORDER_EVENTS_TOPIC = "ordering.order-events";
  private static final List<String> PROJECTION_GROUPS =
      List.of("order-summary-projector", "order-detail-projector", "daily-sales-projector");
  // Lab S22: el participante de inventario consume los comandos del checkout con su grupo.
  private static final String CHECKOUT_COMMANDS_TOPIC = "inventory.checkout-commands";
  private static final List<String> CHECKOUT_GROUPS = List.of("inventory-checkout");
  // Lab S22: el orquestador consume las respuestas del checkout con su grupo.
  private static final String CHECKOUT_REPLIES_TOPIC = "ordering.checkout-replies";
  private static final List<String> CHECKOUT_REPLIES_GROUPS = List.of("checkout-orchestrator");
  // Lab S22 paso 10 (ADR 0022): el participante de Facturación consume sus comandos con su grupo.
  private static final String BILLING_COMMANDS_TOPIC = "billing.checkout-commands";
  private static final List<String> BILLING_GROUPS = List.of("billing-checkout");
  static final String TRUNCATE_DOMAIN =
      """
      TRUNCATE TABLE billing_checkout_outbox, billing_invoice, checkout_command_outbox, checkout_saga, customers, inventory_checkout_outbox, inventory_stock_outbox, order_lines, orders, outbox_event, password_reset_token, refresh_token, stock, stock_reservation, user_account
      RESTART IDENTITY CASCADE
      """;
  private static final List<String> DOMAIN_TABLES =
      Arrays.stream(
              TRUNCATE_DOMAIN
                  .substring(
                      TRUNCATE_DOMAIN.indexOf("TRUNCATE TABLE") + "TRUNCATE TABLE".length(),
                      TRUNCATE_DOMAIN.indexOf("RESTART"))
                  .split(","))
          .map(String::trim)
          .toList();
  @MockitoSpyBean protected Clock spiedClock;
  @MockitoSpyBean protected RedisSessionVersions spiedSessionVersions;
  @MockitoSpyBean protected UserAccounts spiedAccounts;
  @MockitoSpyBean protected UserSummaryQuery spiedUserSummaries;
  @MockitoSpyBean protected StockReservationRepository spiedStockReservations;
  @MockitoSpyBean protected CurrentOrderActor spiedOrderActor;
  @MockitoSpyBean protected OrderRepository spiedOrders;
  @MockitoSpyBean protected OrderSummaryQuery spiedOrderSummaries;
  // Lab S17: un solo puerto de eventos sustituye a OrderCancelledPublisher y
  // OrderConfirmationOutbox.
  @MockitoSpyBean protected PublishOrderEvents spiedOrderEvents;
  @MockitoSpyBean protected InventoryFacade spiedInventory;
  // Lab S22: puertos reales del orquestador para la barrera de concurrencia y los fallos.
  @MockitoSpyBean protected CheckoutSagaStore spiedCheckoutSagas;
  @MockitoSpyBean protected EnqueueCheckoutCommands spiedCheckoutCommands;
  // Pendiente del lab S24 (bound-unexpected-kafka-consumer-retries): fallos dirigidos de
  // proyección.
  @MockitoSpyBean protected ProjectOrderSummary spiedSummaryProjection;
  @MockitoSpyBean protected ProjectOrderDetail spiedDetailProjection;
  @MockitoSpyBean protected ProjectDailySales spiedDailySalesProjection;

  @Autowired private JdbcTemplate cleanupJdbc;
  @Autowired private StringRedisTemplate cleanupRedis;
  @Autowired private MongoTemplate cleanupMongo;
  @Autowired private OutboxKafkaRelay orderEventsRelay;
  @Autowired private InventoryCheckoutKafkaRelay inventoryCheckoutRelay;
  @Autowired private CheckoutCommandKafkaRelay checkoutCommandRelay;
  @Autowired private BillingCheckoutKafkaRelay billingCheckoutRelay;
  @Autowired private LegacyOrderProjectionPass legacyProjectionPass;
  @Autowired private KafkaAdmin kafkaAdmin;

  @Autowired
  @Qualifier("wiremock") private GenericContainer<?> wiremock;

  @Autowired private CircuitBreakerRegistry circuitBreakers;

  @BeforeEach
  void cleanStores() {
    // Ningún evento de un test anterior se proyecta después de vaciar los almacenes. Lab S22: ni
    // ningún comando o respuesta del checkout de un test anterior se procesa después.
    awaitCheckoutFixedPoint();
    awaitProjectionConsumers();
    resetProjectionStores();
    // Lab S22: con dos worktrees en paralelo, el primer flushDb puede superar bajo carga los 200 ms
    // de conexión de application.properties. Solo se reintenta esta limpieza, con límite: el
    // timeout del servicio no cambia (SessionVersionRedisIT prueba que falle rápido).
    org.awaitility.Awaitility.await()
        .atMost(Duration.ofSeconds(10))
        .pollInterval(Duration.ofMillis(250))
        .ignoreExceptionsInstanceOf(DataAccessException.class)
        .until(
            () -> {
              cleanupRedis.execute(
                  (RedisCallback<Void>)
                      connection -> {
                        connection.serverCommands().flushDb();
                        return null;
                      });
              return true;
            });
    wiremock().resetToDefaultMappings();
    wiremock().resetRequests();
    // Lab S25: un circuito abierto por un test (p. ej. "catalog") no se arrastra al siguiente.
    circuitBreakers.getAllCircuitBreakers().forEach(CircuitBreaker::reset);
  }

  private void resetProjectionStores() {
    // Expandir-contraer (lab S24): se vacían solo las tablas de la lista que existen, así los IT de
    // esta versión siguen sirviendo contra el esquema de la siguiente, que puede haber retirado
    // alguna (gate de CI "tests de persistencia de la rama base contra el esquema nuevo").
    List<String> existing =
        cleanupJdbc.queryForList(
            "SELECT table_name FROM information_schema.tables WHERE table_schema = 'public'",
            String.class);
    String tables =
        DOMAIN_TABLES.stream().filter(existing::contains).collect(Collectors.joining(", "));
    cleanupJdbc.execute("TRUNCATE TABLE " + tables + " RESTART IDENTITY CASCADE");
    cleanupMongo.getCollectionNames().forEach(name -> cleanupMongo.remove(new Query(), name));
  }

  protected WireMock wiremock() {
    return new WireMock(wiremock.getHost(), wiremock.getMappedPort(8080));
  }

  protected void runSql(String... statements) {
    for (String statement : statements) {
      cleanupJdbc.execute(statement);
    }
  }

  protected void projectFixtureOrders(Map<UUID, String> names) {
    OrderReadModelFixtures.capture(cleanupJdbc, names);
    awaitOrderProjections();
  }

  /**
   * Proyecta todo lo escrito hasta ahora: publica en el topic lo pendiente del outbox, aplica la
   * pasada legada (filas sin {@code message}, como las de {@link OrderReadModelFixtures}) y espera
   * a que los tres grupos de proyección no tengan lag.
   */
  protected void awaitOrderProjections() {
    org.awaitility.Awaitility.await()
        .atMost(Duration.ofSeconds(30))
        .until(
            () -> {
              orderEventsRelay.publishPending();
              return cleanupJdbc.queryForObject(
                      "select count(*) from outbox_event"
                          + " where message is not null and published_at is null",
                      Long.class)
                  == 0L;
            });
    legacyProjectionPass.run();
    awaitProjectionConsumers();
  }

  /**
   * Lab S22: drena los outboxes del checkout (orquestador, Inventario y Facturación) hasta punto
   * fijo. Consumir una respuesta puede encolar un comando nuevo y consumir un comando puede encolar
   * una respuesta, así que se repite hasta que no quede nada pendiente y los participantes y el
   * orquestador estén al día.
   */
  private void awaitCheckoutFixedPoint() {
    try (Admin admin = Admin.create(kafkaAdmin.getConfigurationProperties())) {
      org.awaitility.Awaitility.await()
          .atMost(Duration.ofSeconds(60))
          .pollInterval(Duration.ofMillis(100))
          .until(
              () -> {
                inventoryCheckoutRelay.publishPending();
                checkoutCommandRelay.publishPending();
                billingCheckoutRelay.publishPending();
                return !hasPendingCheckoutMessages() && checkoutLag(admin) == 0L;
              });
    }
  }

  private boolean hasPendingCheckoutMessages() {
    Long pending =
        cleanupJdbc.queryForObject(
            """
            select (select count(*) from checkout_command_outbox where published_at is null)
                 + (select count(*) from inventory_checkout_outbox where published_at is null)
                 + (select count(*) from billing_checkout_outbox where published_at is null)
            """,
            Long.class);
    return pending != null && pending > 0L;
  }

  private static long checkoutLag(Admin admin) throws Exception {
    return consumerLag(admin, CHECKOUT_COMMANDS_TOPIC, CHECKOUT_GROUPS)
        + consumerLag(admin, CHECKOUT_REPLIES_TOPIC, CHECKOUT_REPLIES_GROUPS)
        + consumerLag(admin, BILLING_COMMANDS_TOPIC, BILLING_GROUPS);
  }

  /**
   * Espera a que los grupos de proyección, el participante de inventario del checkout y el
   * orquestador hayan confirmado todo lo publicado en sus topics.
   */
  protected void awaitProjectionConsumers() {
    try (Admin admin = Admin.create(kafkaAdmin.getConfigurationProperties())) {
      org.awaitility.Awaitility.await()
          .atMost(Duration.ofSeconds(60))
          .pollInterval(Duration.ofMillis(100))
          .until(() -> projectionLag(admin) == 0L);
    }
  }

  private static long projectionLag(Admin admin) throws Exception {
    return consumerLag(admin, ORDER_EVENTS_TOPIC, PROJECTION_GROUPS) + checkoutLag(admin);
  }

  private static long consumerLag(Admin admin, String topic, List<String> groups) throws Exception {
    // Lab S22: un topic que aún no existe (nadie lo ha declarado) no tiene lag.
    if (!admin.listTopics().names().get().contains(topic)) {
      return 0L;
    }
    List<TopicPartition> partitions =
        admin.describeTopics(List.of(topic)).allTopicNames().get().get(topic).partitions().stream()
            .map(partition -> new TopicPartition(topic, partition.partition()))
            .toList();
    Map<TopicPartition, OffsetSpec> latest = new HashMap<>();
    Map<TopicPartition, OffsetSpec> earliest = new HashMap<>();
    partitions.forEach(
        partition -> {
          latest.put(partition, OffsetSpec.latest());
          earliest.put(partition, OffsetSpec.earliest());
        });
    var ends = admin.listOffsets(latest).all().get();
    var starts = admin.listOffsets(earliest).all().get();
    long lag = 0;
    for (String group : groups) {
      Map<TopicPartition, OffsetAndMetadata> committed = committedOffsets(admin, group);
      for (TopicPartition partition : partitions) {
        OffsetAndMetadata position = committed.get(partition);
        long consumed = position == null ? starts.get(partition).offset() : position.offset();
        lag += Math.max(0L, ends.get(partition).offset() - consumed);
      }
    }
    return lag;
  }

  // Un grupo que aún no existe no ha confirmado nada: se cuenta desde el principio y se espera.
  private static Map<TopicPartition, OffsetAndMetadata> committedOffsets(Admin admin, String group)
      throws Exception {
    try {
      return admin.listConsumerGroupOffsets(group).partitionsToOffsetAndMetadata().get();
    } catch (ExecutionException failure) {
      if (failure.getCause() instanceof GroupIdNotFoundException) {
        return Map.of();
      }
      throw failure;
    }
  }

  @AfterEach
  void stopSqlCapture() {
    SqlCapture.stop();
    com.codeja.master_acdc.ordering.OrderMongoCommandCapture.stop();
  }
}
