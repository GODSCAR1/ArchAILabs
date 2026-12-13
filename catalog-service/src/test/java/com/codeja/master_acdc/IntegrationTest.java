package com.codeja.master_acdc;

import com.codeja.master_acdc.catalog.domain.port.ProductEditingRepository;
import com.codeja.master_acdc.catalog.domain.port.ProductRepository;
import com.codeja.master_acdc.catalog.domain.port.ProductSalesView;
import com.codeja.master_acdc.catalog.domain.port.ProjectStock;
import com.github.tomakehurst.wiremock.client.WireMock;
import java.time.Duration;
import org.bson.Document;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.parallel.ResourceLock;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.boot.micrometer.metrics.test.autoconfigure.AutoConfigureMetrics;
import org.springframework.boot.micrometer.tracing.test.autoconfigure.AutoConfigureTracing;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.cache.CacheManager;
import org.springframework.context.annotation.Import;
import org.springframework.dao.DataAccessException;
import org.springframework.data.mongodb.core.MongoTemplate;
import org.springframework.data.redis.core.RedisCallback;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean;
import org.testcontainers.containers.GenericContainer;

/**
 * Base común de integración. Las subclases no añaden configuración de contexto, propiedades,
 * imports ni mocks: cualquier diferencia crea otro contexto y otro juego de contenedores.
 *
 * <p>Los spies envuelven los beans reales y se restablecen después de cada test.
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
  @MockitoSpyBean protected ProductRepository spiedProducts;
  @MockitoSpyBean protected ProductEditingRepository spiedProductEditing;
  // Lab S24: spies comunes de los puertos de proyección (stock y vista de ventas), para que los IT
  // de los consumidores simulen fallos de almacenamiento sin añadir configuración (otro contexto).
  @MockitoSpyBean protected ProjectStock spiedStock;
  @MockitoSpyBean protected ProductSalesView spiedProductSalesView;

  @Autowired private MongoTemplate cleanupMongo;
  @Autowired private StringRedisTemplate cleanupRedis;
  @Autowired private CacheManager cleanupCaches;

  @Autowired
  @Qualifier("wiremock") private GenericContainer<?> wiremock;

  @BeforeEach
  void cleanStores() {
    for (String collection : cleanupMongo.getCollectionNames()) {
      if (!collection.startsWith("system.")) {
        cleanupMongo.getCollection(collection).deleteMany(new Document());
      }
    }
    // Lab S22: con dos worktrees en paralelo, el primer flushDb puede superar bajo carga los 200 ms
    // de conexión de application.properties. Solo se reintenta esta limpieza, con límite: el
    // timeout del servicio no cambia.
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
    for (String name : cleanupCaches.getCacheNames()) {
      var cache = cleanupCaches.getCache(name);
      if (cache != null) {
        cache.clear();
      }
    }
    wiremock().resetToDefaultMappings();
    wiremock().resetRequests();
    wiremock()
        .register(
            com.github.tomakehurst.wiremock.client.WireMock.get(
                    com.github.tomakehurst.wiremock.client.WireMock.urlEqualTo(
                        "/.well-known/jwks.json"))
                .willReturn(
                    com.github.tomakehurst.wiremock.client.WireMock.okJson(TestTokens.jwks())));
  }

  protected WireMock wiremock() {
    return new WireMock(wiremock.getHost(), wiremock.getMappedPort(8080));
  }
}
