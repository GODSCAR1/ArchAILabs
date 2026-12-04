package com.codeja.master_acdc;

import com.codeja.master_acdc.identity.SqlCapture;
import com.codeja.master_acdc.identity.domain.port.UserAccounts;
import com.codeja.master_acdc.identity.domain.port.UserSummaryQuery;
import com.codeja.master_acdc.identity.infrastructure.adapters.out.redis.RedisSessionVersions;
import com.codeja.master_acdc.inventory.api.InventoryFacade;
import com.codeja.master_acdc.inventory.domain.port.StockReservationRepository;
import com.codeja.master_acdc.ordering.OrderReadModelFixtures;
import com.codeja.master_acdc.ordering.api.CurrentOrderActor;
import com.codeja.master_acdc.ordering.application.port.OrderProjectionBatch;
import com.codeja.master_acdc.ordering.application.port.OrderProjectionControl;
import com.codeja.master_acdc.ordering.application.port.OrderSummaryQuery;
import com.codeja.master_acdc.ordering.domain.port.OrderRepository;
import com.codeja.master_acdc.ordering.domain.port.PaymentGateway;
import com.codeja.master_acdc.ordering.domain.port.PublishOrderEvents;
import com.github.tomakehurst.wiremock.client.WireMock;
import java.time.Clock;
import java.time.Duration;
import java.util.Map;
import java.util.UUID;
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
  static final String TRUNCATE_DOMAIN =
      """
      TRUNCATE TABLE customers, inventory_stock_outbox, order_confirmation_outbox, order_lines, orders, outbox_event, projection_checkpoint, projection_failure, password_reset_token, refresh_token, stock, user_account
      RESTART IDENTITY CASCADE
      """;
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

  @Autowired private JdbcTemplate cleanupJdbc;
  @Autowired private StringRedisTemplate cleanupRedis;
  @Autowired private MongoTemplate cleanupMongo;
  @Autowired protected OrderProjectionControl projectionControl;

  @Autowired
  @Qualifier("summaryProjectionBatch") private OrderProjectionBatch summaryBatch;

  @Autowired
  @Qualifier("detailProjectionBatch") private OrderProjectionBatch detailBatch;

  @Autowired
  @Qualifier("wiremock") private GenericContainer<?> wiremock;

  @BeforeEach
  void cleanStores() {
    projectionControl.setEnabled(false);
    projectionControl.pauseAndRun(this::resetProjectionStores);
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
    cleanupJdbc.execute(TRUNCATE_DOMAIN);
    cleanupJdbc.update(
        """
        insert into projection_checkpoint (projection_name, last_event_id)
        values ('order-summaries', 0), ('order-details', 0)
        """);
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

  protected void awaitOrderProjections() {
    projectionControl.setEnabled(true);
    try {
      long horizon =
          cleanupJdbc.queryForObject("select coalesce(max(id), 0) from outbox_event", Long.class);
      org.awaitility.Awaitility.await()
          .atMost(Duration.ofSeconds(60))
          .untilAsserted(
              () -> {
                summaryBatch.run();
                detailBatch.run();
                org.assertj.core.api.Assertions.assertThat(
                        cleanupJdbc.queryForList(
                            """
                            select last_event_id from projection_checkpoint
                            where projection_name in ('order-summaries', 'order-details')
                            """,
                            Long.class))
                    .containsExactlyInAnyOrder(horizon, horizon);
              });
    } finally {
      projectionControl.setEnabled(false);
    }
  }

  @AfterEach
  void stopSqlCapture() {
    SqlCapture.stop();
    com.codeja.master_acdc.ordering.OrderMongoCommandCapture.stop();
  }
}
