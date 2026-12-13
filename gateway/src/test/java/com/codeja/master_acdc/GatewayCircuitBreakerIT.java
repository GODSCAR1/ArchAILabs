package com.codeja.master_acdc;

import static com.github.tomakehurst.wiremock.client.WireMock.aResponse;
import static com.github.tomakehurst.wiremock.client.WireMock.any;
import static com.github.tomakehurst.wiremock.client.WireMock.getRequestedFor;
import static com.github.tomakehurst.wiremock.client.WireMock.postRequestedFor;
import static com.github.tomakehurst.wiremock.client.WireMock.urlPathEqualTo;
import static org.assertj.core.api.Assertions.assertThat;

import com.github.tomakehurst.wiremock.http.Fault;
import io.github.resilience4j.circuitbreaker.CircuitBreakerRegistry;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;

class GatewayCircuitBreakerIT extends IntegrationTest {
  private static final List<String> CIRCUITS = List.of("ordering", "catalog", "payments");
  private static final String UNAVAILABLE =
      "https://api.master-acdc.dev/problems/service-unavailable";
  private static final String GATEWAY_TIMEOUT =
      "https://api.master-acdc.dev/problems/gateway-timeout";

  @Autowired CircuitBreakerRegistry circuits;

  @BeforeEach
  void resetCircuitsBefore() {
    resetCircuits();
  }

  @AfterEach
  void resetCircuitsAfter() {
    resetCircuits();
  }

  private void resetCircuits() {
    CIRCUITS.forEach(name -> circuits.circuitBreaker(name).reset());
  }

  @Test
  @DisplayName("Fallo de Pedidos no corta el catálogo")
  void should_not_cut_catalog_when_ordering_fails() throws Exception {
    ORDERING.stubFor(
        any(urlPathEqualTo("/api/orders"))
            .willReturn(aResponse().withFault(Fault.CONNECTION_RESET_BY_PEER)));
    CATALOG.stubFor(
        any(urlPathEqualTo("/api/products/SKU-1")).willReturn(aResponse().withBody("product")));

    openOrderingCircuit();
    var fallback = postOrder();
    assertThat(fallback.statusCode()).isEqualTo(503);
    assertThat(fallback.body()).contains(UNAVAILABLE);
    assertThat(fallback.headers().firstValue("Retry-After")).isPresent();
    ORDERING.verify(5, postRequestedFor(urlPathEqualTo("/api/orders")));

    var catalog = send("GET", "/api/products/SKU-1", false);
    assertThat(catalog.statusCode()).isEqualTo(200);
    assertThat(catalog.body()).isEqualTo("product");
    CATALOG.verify(1, getRequestedFor(urlPathEqualTo("/api/products/SKU-1")));
  }

  @Test
  @DisplayName("Respuesta 4xx del servicio no abre el circuito")
  void should_keep_circuit_closed_when_service_returns_4xx() throws Exception {
    var body =
        "{\"type\":\"https://api.master-acdc.dev/problems/order-conflict\",\"detail\":\"conflict\"}";
    ORDERING.stubFor(
        any(urlPathEqualTo("/api/orders"))
            .willReturn(
                aResponse()
                    .withStatus(409)
                    .withHeader("Content-Type", "application/problem+json")
                    .withBody(body)));

    for (int i = 0; i < 10; i++) {
      assertThat(postOrder().statusCode()).isEqualTo(409);
    }
    var next = postOrder();
    assertThat(next.statusCode()).isEqualTo(409);
    assertThat(next.body()).isEqualTo(body);
    ORDERING.verify(11, postRequestedFor(urlPathEqualTo("/api/orders")));
  }

  @Test
  @DisplayName("Respuesta 503 de negocio no abre el circuito")
  void should_keep_circuit_closed_when_service_returns_business_503() throws Exception {
    var body =
        "{\"type\":\"https://api.master-acdc.dev/problems/catalog-unavailable\",\"detail\":\"down\"}";
    CATALOG.stubFor(
        any(urlPathEqualTo("/api/products/SKU-1"))
            .willReturn(
                aResponse()
                    .withStatus(503)
                    .withHeader("Content-Type", "application/problem+json")
                    .withBody(body)));

    for (int i = 0; i < 10; i++) {
      var response = send("GET", "/api/products/SKU-1", false);
      assertThat(response.statusCode()).isEqualTo(503);
      assertThat(response.body()).isEqualTo(body);
    }
    assertThat(send("GET", "/api/products/SKU-1", false).body()).isEqualTo(body);
    CATALOG.verify(11, getRequestedFor(urlPathEqualTo("/api/products/SKU-1")));
  }

  @Test
  @DisplayName("Circuitos separados por servicio")
  void should_keep_ordering_when_catalog_circuit_is_open() throws Exception {
    CATALOG.stubFor(
        any(urlPathEqualTo("/api/products/SKU-1"))
            .willReturn(aResponse().withFault(Fault.CONNECTION_RESET_BY_PEER)));
    ORDERING.stubFor(any(urlPathEqualTo("/api/orders")).willReturn(aResponse().withStatus(201)));

    openCatalogCircuit();
    var catalog = send("GET", "/api/products/SKU-1", false);
    assertThat(catalog.statusCode()).isEqualTo(503);
    assertThat(catalog.body()).contains(UNAVAILABLE);

    var order = postOrder();
    assertThat(order.statusCode()).isEqualTo(201);
    ORDERING.verify(1, postRequestedFor(urlPathEqualTo("/api/orders")));
  }

  @Test
  @DisplayName("Respuesta de 3 s pasa sin abrir el circuito")
  void should_pass_slow_response_when_under_read_timeout() throws Exception {
    ORDERING.stubFor(
        any(urlPathEqualTo("/api/orders"))
            .willReturn(aResponse().withStatus(201).withFixedDelay(3000)));

    var started = System.nanoTime();
    var response = postOrder();
    var elapsed = Duration.ofNanos(System.nanoTime() - started);

    assertThat(response.statusCode()).isEqualTo(201);
    assertThat(elapsed).isGreaterThanOrEqualTo(Duration.ofSeconds(3));
    ORDERING.verify(1, postRequestedFor(urlPathEqualTo("/api/orders")));
  }

  @Test
  @DisplayName("Timeout responde 504 con Retry-After")
  void should_respond_gateway_timeout_when_service_is_slow() throws Exception {
    CATALOG.stubFor(
        any(urlPathEqualTo("/api/products/slow"))
            .willReturn(aResponse().withFixedDelay(9000).withBody("late")));

    var started = System.nanoTime();
    var response = send("GET", "/api/products/slow", false);
    var elapsed = Duration.ofNanos(System.nanoTime() - started);

    assertThat(response.statusCode()).isEqualTo(504);
    assertThat(response.body()).contains(GATEWAY_TIMEOUT);
    assertThat(response.headers().firstValue("Retry-After")).hasValue("1");
    assertThat(elapsed).isLessThan(Duration.ofMillis(8000));
    CATALOG.verify(1, getRequestedFor(urlPathEqualTo("/api/products/slow")));
  }

  @Test
  @DisplayName("Servicio caído responde 503 con Retry-After y abre el circuito")
  void should_open_circuit_when_service_is_down() throws Exception {
    ORDERING.stubFor(
        any(urlPathEqualTo("/api/orders"))
            .willReturn(aResponse().withFault(Fault.CONNECTION_RESET_BY_PEER)));

    openOrderingCircuit();
    var fallback = postOrder();

    assertThat(fallback.statusCode()).isEqualTo(503);
    assertThat(fallback.body()).contains(UNAVAILABLE);
    assertThat(fallback.body()).contains("\"traceId\"");
    assertThat(fallback.headers().firstValue("Retry-After")).hasValue("10");
    ORDERING.verify(5, postRequestedFor(urlPathEqualTo("/api/orders")));
  }

  @Test
  @DisplayName("Servicio supera el timeout de lectura")
  void should_respond_timeout_with_retry_after_when_catalog_is_slow() throws Exception {
    CATALOG.stubFor(
        any(urlPathEqualTo("/api/products/slow"))
            .willReturn(aResponse().withFixedDelay(9000).withBody("late")));

    var response = send("GET", "/api/products/slow", false);

    assertThat(response.statusCode()).isEqualTo(504);
    assertThat(response.body()).contains(GATEWAY_TIMEOUT);
    assertThat(response.headers().firstValue("Retry-After")).hasValue("1");
    assertThat(response.headers().firstValue("Content-Type"))
        .hasValueSatisfying(value -> assertThat(value).startsWith("application/problem+json"));
  }

  @Test
  @DisplayName("Conexión de lectura al servicio falla")
  void should_respond_unavailable_with_retry_after_when_read_connection_fails() throws Exception {
    CATALOG.stubFor(
        any(urlPathEqualTo("/api/products/SKU-1"))
            .willReturn(aResponse().withFault(Fault.CONNECTION_RESET_BY_PEER)));

    var response = send("GET", "/api/products/SKU-1", false);

    assertThat(response.statusCode()).isEqualTo(503);
    assertThat(response.body()).contains(UNAVAILABLE);
    assertThat(response.headers().firstValue("Retry-After")).hasValue("1");
  }

  @Test
  @DisplayName("Conexión de escritura al servicio falla")
  void should_respond_unavailable_with_retry_after_when_write_connection_fails() throws Exception {
    ORDERING.stubFor(
        any(urlPathEqualTo("/api/orders"))
            .willReturn(aResponse().withFault(Fault.CONNECTION_RESET_BY_PEER)));

    var response = postOrder();

    assertThat(response.statusCode()).isEqualTo(503);
    assertThat(response.body()).contains(UNAVAILABLE);
    assertThat(response.headers().firstValue("Retry-After")).hasValue("1");
    ORDERING.verify(1, postRequestedFor(urlPathEqualTo("/api/orders")));
  }

  @Test
  @DisplayName("Petición directa al fallback se rechaza")
  void should_reject_direct_request_when_client_calls_fallback() throws Exception {
    var get = send("GET", "/fallback/unavailable", false);
    var post = send("POST", "/fallback/unavailable", true);

    assertThat(get.statusCode()).isEqualTo(403);
    assertThat(post.statusCode()).isEqualTo(403);
    assertThat(get.body()).doesNotContain(UNAVAILABLE);
    assertThat(post.body()).doesNotContain(UNAVAILABLE);
  }

  private void openOrderingCircuit() throws Exception {
    for (int i = 0; i < 5; i++) {
      assertThat(postOrder().statusCode()).isEqualTo(503);
    }
  }

  private void openCatalogCircuit() throws Exception {
    for (int i = 0; i < 5; i++) {
      assertThat(send("GET", "/api/products/SKU-1", false).statusCode()).isEqualTo(503);
    }
  }

  private HttpResponse<String> postOrder() throws Exception {
    return send("POST", "/api/orders", true);
  }

  private HttpResponse<String> send(String method, String path, boolean authenticated)
      throws Exception {
    var builder =
        HttpRequest.newBuilder(URI.create("http://localhost:" + port + path))
            .method(method, HttpRequest.BodyPublishers.ofString(""));
    if (authenticated) {
      builder.header(
          "Authorization",
          "Bearer "
              + GatewaySecurityMatrixIT.signed(
                  KEY,
                  "https://api.master-acdc.dev",
                  "master-acdc-api",
                  Instant.parse("2100-01-01T00:00:00Z")));
    }
    return HttpClient.newBuilder()
        .version(HttpClient.Version.HTTP_1_1)
        .build()
        .send(builder.build(), HttpResponse.BodyHandlers.ofString());
  }
}
