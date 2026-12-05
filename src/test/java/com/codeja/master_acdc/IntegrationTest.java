package com.codeja.master_acdc;

import com.codeja.master_acdc.identity.SqlCapture;
import com.codeja.master_acdc.identity.domain.port.UserAccounts;
import com.codeja.master_acdc.identity.domain.port.UserSummaryQuery;
import com.codeja.master_acdc.identity.infrastructure.adapters.out.redis.RedisSessionVersions;
import com.codeja.master_acdc.inventory.api.InventoryFacade;
import com.codeja.master_acdc.inventory.domain.port.StockReservationRepository;
import com.codeja.master_acdc.ordering.OrderReadModelFixtures;
import com.codeja.master_acdc.ordering.api.CurrentOrderActor;
import com.codeja.master_acdc.ordering.application.port.OrderSummaryQuery;
import com.codeja.master_acdc.ordering.application.port.ProjectDailySales;
import com.codeja.master_acdc.ordering.application.port.ProjectOrderDetail;
import com.codeja.master_acdc.ordering.application.port.ProjectOrderSummary;
import com.codeja.master_acdc.ordering.domain.port.OrderRepository;
import com.codeja.master_acdc.ordering.domain.port.PaymentGateway;
import com.codeja.master_acdc.ordering.domain.port.PublishOrderEvents;
import com.codeja.master_acdc.ordering.infrastructure.adapters.in.projection.LegacyOrderProjectionPass;
import com.codeja.master_acdc.ordering.infrastructure.adapters.out.messaging.OutboxKafkaRelay;
import com.github.tomakehurst.wiremock.client.WireMock;
import java.time.Clock;
import java.time.Duration;
import java.util.Arrays;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.stream.Collectors;
import org.apache.kafka.clients.admin.Admin;
import org.apache.kafka.clients.admin.OffsetSpec;
import org.apache.kafka.clients.consumer.OffsetAndMetadata;
import org.apache.kafka.common.TopicPartition;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.parallel.ResourceLock;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.annotation.Import;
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
  static final String TRUNCATE_DOMAIN =
      """
      TRUNCATE TABLE customers, inventory_stock_outbox, order_confirmation_outbox, order_lines, orders, outbox_event, projection_checkpoint, projection_failure, password_reset_token, refresh_token, stock, user_account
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
  @MockitoSpyBean protected PaymentGateway spiedPaymentGateway;
  @MockitoSpyBean protected InventoryFacade spiedInventory;
  // Pendiente del lab S24 (bound-unexpected-kafka-consumer-retries): fallos dirigidos de
  // proyección.
  @MockitoSpyBean protected ProjectOrderSummary spiedSummaryProjection;
  @MockitoSpyBean protected ProjectOrderDetail spiedDetailProjection;
  @MockitoSpyBean protected ProjectDailySales spiedDailySalesProjection;

  @Autowired private JdbcTemplate cleanupJdbc;
  @Autowired private StringRedisTemplate cleanupRedis;
  @Autowired private MongoTemplate cleanupMongo;
  @Autowired private OutboxKafkaRelay orderEventsRelay;
  @Autowired private LegacyOrderProjectionPass legacyProjectionPass;
  @Autowired private KafkaAdmin kafkaAdmin;

  @Autowired
  @Qualifier("wiremock") private GenericContainer<?> wiremock;

  @BeforeEach
  void cleanStores() {
    // Ningún evento de un test anterior se proyecta después de vaciar los almacenes.
    awaitProjectionConsumers();
    resetProjectionStores();
    cleanupRedis.execute(
        (RedisCallback<Void>)
            connection -> {
              connection.serverCommands().flushDb();
              return null;
            });
    wiremock().resetToDefaultMappings();
    wiremock().resetRequests();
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

  /** Espera a que los grupos de proyección hayan confirmado todo lo publicado en el topic. */
  protected void awaitProjectionConsumers() {
    try (Admin admin = Admin.create(kafkaAdmin.getConfigurationProperties())) {
      org.awaitility.Awaitility.await()
          .atMost(Duration.ofSeconds(60))
          .pollInterval(Duration.ofMillis(100))
          .until(() -> projectionLag(admin) == 0L);
    }
  }

  private static long projectionLag(Admin admin) throws Exception {
    List<TopicPartition> partitions =
        admin
            .describeTopics(List.of(ORDER_EVENTS_TOPIC))
            .allTopicNames()
            .get()
            .get(ORDER_EVENTS_TOPIC)
            .partitions()
            .stream()
            .map(partition -> new TopicPartition(ORDER_EVENTS_TOPIC, partition.partition()))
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
    for (String group : PROJECTION_GROUPS) {
      Map<TopicPartition, OffsetAndMetadata> committed =
          admin.listConsumerGroupOffsets(group).partitionsToOffsetAndMetadata().get();
      for (TopicPartition partition : partitions) {
        OffsetAndMetadata position = committed.get(partition);
        long consumed = position == null ? starts.get(partition).offset() : position.offset();
        lag += Math.max(0L, ends.get(partition).offset() - consumed);
      }
    }
    return lag;
  }

  @AfterEach
  void stopSqlCapture() {
    SqlCapture.stop();
    com.codeja.master_acdc.ordering.OrderMongoCommandCapture.stop();
  }
}
