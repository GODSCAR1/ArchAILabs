package com.codeja.master_acdc;

import com.codeja.master_acdc.catalog.domain.port.ProductEditingRepository;
import com.codeja.master_acdc.catalog.domain.port.ProductRepository;
import com.codeja.master_acdc.catalog.domain.port.ProductSalesView;
import com.codeja.master_acdc.catalog.domain.port.ProjectStock;
import com.github.tomakehurst.wiremock.client.WireMock;
import org.bson.Document;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.parallel.ResourceLock;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.cache.CacheManager;
import org.springframework.context.annotation.Import;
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
    cleanupRedis.execute(
        (RedisCallback<Void>)
            connection -> {
              connection.serverCommands().flushDb();
              return null;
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
