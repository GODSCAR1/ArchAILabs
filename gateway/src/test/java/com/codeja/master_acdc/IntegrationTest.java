package com.codeja.master_acdc;

import static com.github.tomakehurst.wiremock.client.WireMock.aResponse;
import static com.github.tomakehurst.wiremock.client.WireMock.get;
import static com.github.tomakehurst.wiremock.client.WireMock.urlEqualTo;
import static com.github.tomakehurst.wiremock.core.WireMockConfiguration.wireMockConfig;

import com.codeja.master_acdc.gateway.GatewayApplication;
import com.github.tomakehurst.wiremock.WireMockServer;
import com.nimbusds.jose.JOSEException;
import com.nimbusds.jose.jwk.JWKSet;
import com.nimbusds.jose.jwk.RSAKey;
import com.nimbusds.jose.jwk.gen.RSAKeyGenerator;
import io.github.bucket4j.distributed.proxy.AsyncProxyManager;
import org.junit.jupiter.api.BeforeEach;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.micrometer.metrics.test.autoconfigure.AutoConfigureMetrics;
import org.springframework.boot.micrometer.tracing.test.autoconfigure.AutoConfigureTracing;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.SpringBootTest.WebEnvironment;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.web.context.WebApplicationContext;

// Lab S26: en los tests Boot no configura métricas ni trazado por defecto. Sin endpoints OTLP
// (solo los pone el compose) no se exporta nada a la red.
@AutoConfigureMetrics
@AutoConfigureTracing
@SpringBootTest(classes = GatewayApplication.class, webEnvironment = WebEnvironment.RANDOM_PORT)
abstract class IntegrationTest {
  static final WireMockServer ORDERING =
      new WireMockServer(wireMockConfig().dynamicPort().http2PlainDisabled(true));
  static final WireMockServer CATALOG =
      new WireMockServer(wireMockConfig().dynamicPort().http2PlainDisabled(true));
  static final WireMockServer PAYMENTS =
      new WireMockServer(wireMockConfig().dynamicPort().http2PlainDisabled(true));
  static final RSAKey KEY = createKey();

  static {
    ORDERING.start();
    CATALOG.start();
    PAYMENTS.start();
    Runtime.getRuntime()
        .addShutdownHook(
            new Thread(
                () -> {
                  ORDERING.stop();
                  CATALOG.stop();
                  PAYMENTS.stop();
                }));
  }

  @LocalServerPort int port;
  @Autowired AsyncProxyManager<String> buckets;
  @Autowired WebApplicationContext webContext;

  @BeforeEach
  void resetBuckets() {
    ORDERING.resetAll();
    CATALOG.resetAll();
    PAYMENTS.resetAll();
    ORDERING.stubFor(
        get(urlEqualTo("/.well-known/jwks.json"))
            .willReturn(
                aResponse()
                    .withHeader("Content-Type", "application/json")
                    .withBody(new JWKSet(KEY.toPublicJWK()).toString())));
    buckets.removeProxy("orders:user").join();
    buckets.removeProxy("orders:other").join();
    buckets.removeProxy("login:127.0.0.1").join();
    buckets.removeProxy("login:0:0:0:0:0:0:0:1").join();
  }

  @DynamicPropertySource
  static void properties(DynamicPropertyRegistry registry) {
    registry.add("shop.services.ordering", ORDERING::baseUrl);
    registry.add("shop.services.catalog", CATALOG::baseUrl);
    registry.add("shop.services.payments", PAYMENTS::baseUrl);
  }

  static RSAKey createKey() {
    try {
      return new RSAKeyGenerator(2048).keyID("test-key").generate();
    } catch (JOSEException e) {
      throw new IllegalStateException("Cannot generate test key", e);
    }
  }
}
