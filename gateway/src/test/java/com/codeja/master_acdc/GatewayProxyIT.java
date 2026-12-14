package com.codeja.master_acdc;

import static com.github.tomakehurst.wiremock.client.WireMock.aResponse;
import static com.github.tomakehurst.wiremock.client.WireMock.any;
import static com.github.tomakehurst.wiremock.client.WireMock.anyRequestedFor;
import static com.github.tomakehurst.wiremock.client.WireMock.equalTo;
import static com.github.tomakehurst.wiremock.client.WireMock.getRequestedFor;
import static com.github.tomakehurst.wiremock.client.WireMock.postRequestedFor;
import static com.github.tomakehurst.wiremock.client.WireMock.urlEqualTo;
import static com.github.tomakehurst.wiremock.client.WireMock.urlPathEqualTo;
import static org.assertj.core.api.Assertions.assertThat;

import com.github.tomakehurst.wiremock.WireMockServer;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Instant;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

class GatewayProxyIT extends IntegrationTest {
  private static final java.util.List<String> IDENTITY_HEADERS =
      java.util.List.of(
          "x-CUSTOMER-id",
          "X-User-Id",
          "X-User",
          "X-Username",
          "X-Authenticated-User",
          "X-Principal",
          "X-Role",
          "X-Roles",
          "X-Authorities",
          "X-Permissions",
          "X-Auth-Request-User",
          "X-Forwarded-User",
          "X-Forwarded-Email",
          "X-Forwarded-Roles");

  @BeforeEach
  void setup() {
    ORDERING.resetRequests();
    CATALOG.resetAll();
    PAYMENTS.resetAll();
  }

  @Test
  @DisplayName("Producto público llega a Catálogo")
  void should_proxy_product_when_requested_anonymously() throws Exception {
    CATALOG.stubFor(
        any(urlPathEqualTo("/api/products/SKU-1")).willReturn(aResponse().withBody("product")));
    var response = send("GET", "/api/products/SKU-1?locale=es", "", false);
    assertThat(response.statusCode()).isEqualTo(200);
    assertThat(response.body()).isEqualTo("product");
    CATALOG.verify(1, anyRequestedFor(urlEqualTo("/api/products/SKU-1?locale=es")));
    ORDERING.verify(0, anyRequestedFor(urlPathEqualTo("/api/products/SKU-1")));
  }

  @Test
  @DisplayName("Servicio supera el timeout de lectura")
  void should_timeout_when_catalog_is_slow() throws Exception {
    CATALOG.stubFor(
        any(urlPathEqualTo("/api/products/slow"))
            .willReturn(aResponse().withFixedDelay(10000).withBody("late")));
    var start = System.nanoTime();
    var response = send("GET", "/api/products/slow", "", false);
    var elapsed = java.time.Duration.ofNanos(System.nanoTime() - start);
    assertThat(response.statusCode()).isEqualTo(504);
    assertThat(response.body()).contains("gateway-timeout");
    assertThat(elapsed).isLessThan(java.time.Duration.ofMillis(8500));
    CATALOG.verify(1, getRequestedFor(urlPathEqualTo("/api/products/slow")));
  }

  @Test
  @DisplayName("Conexión de lectura al servicio falla")
  void should_return_unavailable_when_connection_is_reset() throws Exception {
    CATALOG.stubFor(
        any(urlPathEqualTo("/api/products/SKU-1"))
            .willReturn(
                aResponse()
                    .withFault(
                        com.github.tomakehurst.wiremock.http.Fault.CONNECTION_RESET_BY_PEER)));
    var response = send("GET", "/api/products/SKU-1", "", false);
    assertThat(response.statusCode()).isEqualTo(503);
    assertThat(response.body()).contains("service-unavailable");
    assertThat(response.headers().firstValue("Content-Type"))
        .hasValueSatisfying(value -> assertThat(value).startsWith("application/problem+json"));
    assertThat(CATALOG.getAllServeEvents()).hasSizeBetween(1, 2);
  }

  @Test
  @DisplayName("Conexión de escritura al servicio falla")
  void should_not_retry_order_when_connection_is_reset() throws Exception {
    ORDERING.stubFor(
        any(urlPathEqualTo("/api/orders"))
            .willReturn(
                aResponse()
                    .withFault(
                        com.github.tomakehurst.wiremock.http.Fault.CONNECTION_RESET_BY_PEER)));
    var response = send("POST", "/api/orders", "order", true);
    assertThat(response.statusCode()).isEqualTo(503);
    assertThat(response.body()).contains("service-unavailable");
    assertThat(response.headers().firstValue("Content-Type"))
        .hasValueSatisfying(value -> assertThat(value).startsWith("application/problem+json"));
    ORDERING.verify(1, postRequestedFor(urlPathEqualTo("/api/orders")));
  }

  @Test
  @DisplayName("Reserva llega a Pedidos y no a Catálogo")
  void should_proxy_reservation_when_requested() throws Exception {
    ORDERING.stubFor(
        any(urlPathEqualTo("/api/products/SKU-1/reservations"))
            .willReturn(aResponse().withStatus(201)));
    var response = send("POST", "/api/products/SKU-1/reservations", "body", true);
    assertThat(response.statusCode()).isEqualTo(201);
    ORDERING.verify(
        1,
        postRequestedFor(urlPathEqualTo("/api/products/SKU-1/reservations"))
            .withRequestBody(equalTo("body")));
    CATALOG.verify(0, anyRequestedFor(urlPathEqualTo("/api/products/SKU-1/reservations")));
  }

  @Test
  @DisplayName("Rutas declaradas alcanzan su servicio")
  void should_proxy_declared_routes_when_requested() throws Exception {
    verifyRoute(ORDERING, "GET", "/api/orders");
    verifyRoute(ORDERING, "POST", "/api/auth/login");
    verifyRoute(ORDERING, "GET", "/api/admin/users");
    verifyRoute(ORDERING, "GET", "/api/users/me");
    verifyRoute(CATALOG, "GET", "/api/products");
    verifyRoute(PAYMENTS, "POST", "/api/payments/authorizations");
  }

  @Test
  @DisplayName("Cabeceras de identidad no llegan a ningún destino")
  void should_remove_identity_when_proxying_any_route_group() throws Exception {
    checkHeaders(ORDERING, "POST", "/api/orders");
    checkHeaders(ORDERING, "POST", "/api/auth/login");
    checkHeaders(ORDERING, "POST", "/api/auth/refresh");
    checkHeaders(ORDERING, "POST", "/api/products/SKU-1/reservations");
    checkHeaders(ORDERING, "GET", "/api/admin/users");
    checkHeaders(CATALOG, "GET", "/api/products");
    checkHeaders(PAYMENTS, "POST", "/api/payments/authorizations");
  }

  @Test
  @DisplayName("Refresh y logout conservan cookies y CSRF")
  void should_preserve_cookies_when_refreshing_or_logging_out() throws Exception {
    for (var path : new String[] {"/api/auth/refresh", "/api/auth/logout"}) {
      var statusCode = path.endsWith("logout") ? 204 : 200;
      ORDERING.stubFor(
          any(urlPathEqualTo(path))
              .willReturn(
                  aResponse().withStatus(statusCode).withHeader("Set-Cookie", "a=1", "b=2")));
      var request =
          HttpRequest.newBuilder(URI.create("http://localhost:" + port + path))
              .header("Cookie", "a=1")
              .header("X-XSRF-TOKEN", "csrf")
              .POST(HttpRequest.BodyPublishers.noBody())
              .build();
      var response = HttpClient.newHttpClient().send(request, HttpResponse.BodyHandlers.ofString());
      assertThat(response.statusCode()).isEqualTo(statusCode);
      assertThat(response.headers().allValues("Set-Cookie"))
          .containsExactlyInAnyOrder("a=1", "b=2");
      ORDERING.verify(
          1,
          postRequestedFor(urlPathEqualTo(path))
              .withHeader("Cookie", equalTo("a=1"))
              .withHeader("X-XSRF-TOKEN", equalTo("csrf")));
    }
  }

  private void checkHeaders(WireMockServer server, String method, String path) throws Exception {
    server.stubFor(any(urlPathEqualTo(path)).willReturn(aResponse().withStatus(200)));
    var value = token();
    var builder =
        HttpRequest.newBuilder(URI.create("http://localhost:" + port + path))
            .header("Authorization", "Bearer " + value)
            .method(method, HttpRequest.BodyPublishers.noBody());
    IDENTITY_HEADERS.forEach(name -> builder.header(name, "untrusted"));
    var response =
        HttpClient.newHttpClient().send(builder.build(), HttpResponse.BodyHandlers.ofString());
    assertThat(response.statusCode()).isEqualTo(200);
    server.verify(
        1,
        anyRequestedFor(urlPathEqualTo(path))
            .withHeader("Authorization", equalTo("Bearer " + value)));
    var forwarded =
        server.getAllServeEvents().stream()
            .filter(event -> event.getRequest().getUrl().equals(path))
            .findFirst()
            .orElseThrow();
    IDENTITY_HEADERS.forEach(name -> assertThat(forwarded.getRequest().getHeader(name)).isNull());
  }

  @Test
  @DisplayName("Contratos internos no se exponen")
  void should_not_proxy_internal_paths_when_authenticated() throws Exception {
    assertThat(send("GET", "/actuator/health", "", true).statusCode()).isEqualTo(404); // S26
    ORDERING.resetRequests();
    for (var path :
        new String[] {"/internal/catalog/stock", "/.well-known/jwks.json", "/api/categories"}) {
      var response = send(path.startsWith("/internal/") ? "PUT" : "GET", path, "", true);
      assertThat(response.statusCode()).isEqualTo(404);
      assertThat(response.body()).contains("about:blank");
      CATALOG.verify(0, anyRequestedFor(urlPathEqualTo(path)));
      PAYMENTS.verify(0, anyRequestedFor(urlPathEqualTo(path)));
      ORDERING.verify(0, anyRequestedFor(urlPathEqualTo(path)));
    }
  }

  @Test
  void should_preserve_service_limit_when_service_returns_429() throws Exception {
    ORDERING.stubFor(
        any(urlPathEqualTo("/api/orders"))
            .willReturn(aResponse().withStatus(429).withBody("service limit")));
    var response = send("GET", "/api/orders", "", true);
    assertThat(response.statusCode()).isEqualTo(429);
    assertThat(response.body()).isEqualTo("service limit");
    ORDERING.verify(1, getRequestedFor(urlPathEqualTo("/api/orders")));
  }

  @Test
  @DisplayName("Conflicto del servicio llega intacto")
  void should_preserve_bytes_when_order_service_returns_conflict() throws Exception {
    var body =
        "{\"type\":\"https://api.master-acdc.dev/problems/order-conflict\",\"detail\":\"conflict\"}";
    ORDERING.stubFor(
        any(urlPathEqualTo("/api/orders"))
            .willReturn(
                aResponse()
                    .withStatus(409)
                    .withHeader("Content-Type", "application/problem+json")
                    .withBody(body)));
    assertOpaque("POST", "/api/orders", body, 409, true);
    ORDERING.verify(1, postRequestedFor(urlPathEqualTo("/api/orders")));
  }

  @Test
  @DisplayName("Error 5xx del servicio no se reescribe")
  void should_preserve_bytes_when_catalog_returns_service_error() throws Exception {
    var body =
        "{\"type\":\"https://api.master-acdc.dev/problems/catalog-unavailable\",\"detail\":\"down\"}";
    CATALOG.stubFor(
        any(urlPathEqualTo("/api/products/SKU-1"))
            .willReturn(
                aResponse()
                    .withStatus(503)
                    .withHeader("Content-Type", "application/problem+json")
                    .withBody(body)));
    assertOpaque("GET", "/api/products/SKU-1", body, 503, false);
    CATALOG.verify(1, getRequestedFor(urlPathEqualTo("/api/products/SKU-1")));
  }

  private void assertOpaque(String method, String path, String body, int status, boolean auth)
      throws Exception {
    var builder =
        HttpRequest.newBuilder(URI.create("http://localhost:" + port + path))
            .method(method, HttpRequest.BodyPublishers.noBody());
    if (auth) {
      builder.header("Authorization", "Bearer " + token());
    }
    var response =
        HttpClient.newHttpClient().send(builder.build(), HttpResponse.BodyHandlers.ofByteArray());
    assertThat(response.statusCode()).isEqualTo(status);
    assertThat(response.headers().firstValue("Content-Type")).hasValue("application/problem+json");
    assertThat(response.body()).isEqualTo(body.getBytes(java.nio.charset.StandardCharsets.UTF_8));
  }

  @Test
  @DisplayName("Pedido autenticado conserva Authorization")
  void should_preserve_authorization_when_proxying_order() throws Exception {
    ORDERING.stubFor(
        any(urlPathEqualTo("/api/orders"))
            .willReturn(aResponse().withStatus(201).withBody("created")));
    var token = token();
    var response = sendWithToken("POST", "/api/orders", "body", token);
    assertThat(response.statusCode()).isEqualTo(201);
    assertThat(response.body()).isEqualTo("created");
    ORDERING.verify(
        1,
        postRequestedFor(urlPathEqualTo("/api/orders"))
            .withHeader("Authorization", equalTo("Bearer " + token)));
  }

  @Test
  @DisplayName("Aceptación de compra conserva Location y ETag")
  void should_preserve_acceptance_when_ordering_accepts_checkout() throws Exception {
    var id = java.util.UUID.randomUUID();
    var location = "/api/orders/" + id;
    var body =
        """
        {"id":"%s","status":"PENDING","lines":[{"productId":"A01","quantity":2}]}
        """
            .formatted(id);
    ORDERING.stubFor(
        any(urlPathEqualTo("/api/orders"))
            .willReturn(
                aResponse()
                    .withStatus(202)
                    .withHeader("Content-Type", "application/json")
                    .withHeader("Location", location)
                    .withHeader("ETag", "\"1\"")
                    .withBody(body)));
    var token = token();
    var response = sendWithToken("POST", "/api/orders", "body", token);
    assertThat(response.statusCode()).isEqualTo(202);
    assertThat(response.body()).isEqualTo(body);
    assertThat(response.headers().firstValue("Location")).hasValue(location);
    assertThat(response.headers().firstValue("ETag")).hasValue("\"1\"");
    ORDERING.verify(
        1,
        postRequestedFor(urlPathEqualTo("/api/orders"))
            .withHeader("Authorization", equalTo("Bearer " + token)));
  }

  @Test
  @DisplayName("Confirmación retirada conserva el rechazo de Pedidos")
  void should_preserve_not_found_when_retired_confirmation_is_proxied() throws Exception {
    var path = "/api/orders/" + java.util.UUID.randomUUID() + "/confirmation";
    var body = "{\"type\":\"about:blank\",\"title\":\"Not Found\",\"status\":404}";
    ORDERING.stubFor(
        any(urlPathEqualTo(path))
            .willReturn(
                aResponse()
                    .withStatus(404)
                    .withHeader("Content-Type", "application/problem+json")
                    .withBody(body)));
    var token = token();
    var response = sendWithToken("POST", path, "", token);
    assertThat(response.statusCode()).isEqualTo(404);
    assertThat(response.body()).isEqualTo(body);
    assertThat(response.headers().firstValue("Content-Type")).hasValue("application/problem+json");
    ORDERING.verify(
        1,
        postRequestedFor(urlPathEqualTo(path))
            .withHeader("Authorization", equalTo("Bearer " + token)));
    ORDERING.resetRequests();
    var anonymous = send("POST", path, "", false);
    assertThat(anonymous.statusCode()).isEqualTo(401);
    assertThat(anonymous.body()).contains("https://api.master-acdc.dev/problems/unauthorized");
    assertThat(anonymous.headers().firstValue("WWW-Authenticate"))
        .hasValueSatisfying(value -> assertThat(value).startsWith("Bearer"));
    ORDERING.verify(0, postRequestedFor(urlPathEqualTo(path)));
  }

  @Test
  @DisplayName("Petición 61 del mismo sujeto se limita")
  void should_limit_order_when_subject_exhausts_bucket() throws Exception {
    ORDERING.stubFor(any(urlPathEqualTo("/api/orders")).willReturn(aResponse().withStatus(201)));
    var token = token();
    for (int i = 0; i < 60; i++) {
      assertThat(sendWithToken("POST", "/api/orders", "", token).statusCode()).isEqualTo(201);
    }
    var response = sendWithToken("POST", "/api/orders", "", token);
    assertThat(response.statusCode()).isEqualTo(429);
    assertThat(response.body()).contains("too-many-requests");
    assertThat(response.headers().firstValue("Retry-After")).hasValue("60");
    ORDERING.verify(60, postRequestedFor(urlPathEqualTo("/api/orders")));
  }

  @Test
  @DisplayName("Renovar el token no renueva el cupo")
  void should_keep_limit_when_token_changes_for_same_subject() throws Exception {
    ORDERING.stubFor(any(urlPathEqualTo("/api/orders")).willReturn(aResponse().withStatus(200)));
    ORDERING.stubFor(
        any(urlPathEqualTo("/api/orders/123")).willReturn(aResponse().withStatus(200)));
    var first = token();
    for (int i = 0; i < 60; i++) {
      assertThat(sendWithToken("GET", "/api/orders", "", first).statusCode()).isEqualTo(200);
    }
    var renewed =
        GatewaySecurityMatrixIT.signed(
            KEY,
            "https://api.master-acdc.dev",
            "master-acdc-api",
            Instant.parse("2099-01-01T00:00:00Z"));
    assertThat(renewed).isNotEqualTo(first);
    assertThat(sendWithToken("GET", "/api/orders/123", "", renewed).statusCode()).isEqualTo(429);
    var other =
        GatewaySecurityMatrixIT.signedForSubject(
            KEY,
            "https://api.master-acdc.dev",
            "master-acdc-api",
            Instant.parse("2100-01-01T00:00:00Z"),
            "other");
    assertThat(sendWithToken("GET", "/api/orders", "", other).statusCode()).isEqualTo(200);
    ORDERING.verify(61, getRequestedFor(urlPathEqualTo("/api/orders")));
    ORDERING.verify(0, getRequestedFor(urlPathEqualTo("/api/orders/123")));
  }

  @Test
  @DisplayName("Login 11 de la misma IP se limita")
  void should_limit_login_when_forwarded_address_changes() throws Exception {
    ORDERING.stubFor(
        any(urlPathEqualTo("/api/auth/login")).willReturn(aResponse().withStatus(200)));
    try (var client = HttpClient.newBuilder().version(HttpClient.Version.HTTP_1_1).build()) {
      for (int i = 0; i < 11; i++) {
        var request =
            HttpRequest.newBuilder(URI.create("http://localhost:" + port + "/api/auth/login"))
                .header("X-Forwarded-For", "192.0.2." + i)
                .POST(HttpRequest.BodyPublishers.noBody())
                .build();
        var response = client.send(request, HttpResponse.BodyHandlers.ofString());
        assertThat(response.statusCode()).isEqualTo(i == 10 ? 429 : 200);
        if (i == 10) {
          assertThat(response.body()).contains("too-many-requests");
          assertThat(response.headers().firstValue("Retry-After")).hasValue("60");
        }
      }
    }
    ORDERING.verify(10, postRequestedFor(urlPathEqualTo("/api/auth/login")));
  }

  @Test
  @DisplayName("IP distinta y refresh conservan su acceso")
  void should_allow_other_address_and_refresh_when_login_limit_is_exhausted() throws Exception {
    ORDERING.stubFor(
        any(urlPathEqualTo("/api/auth/login")).willReturn(aResponse().withStatus(200)));
    ORDERING.stubFor(
        any(urlPathEqualTo("/api/auth/refresh")).willReturn(aResponse().withStatus(200)));
    // HTTP real desde dos direcciones de loopback: el gateway usa la IP del socket, como en
    // producción. Las peticiones simuladas sin longitud de cuerpo que reenviaba el gateway
    // rompían en CI dentro del HttpClient del JDK (docs/lab-s23.md).
    var first = java.net.InetAddress.getByAddress(new byte[] {127, 0, 0, 2});
    var second = java.net.InetAddress.getByAddress(new byte[] {127, 0, 0, 3});
    try (var fromFirst = clientFrom(first);
        var fromSecond = clientFrom(second)) {
      for (int i = 0; i < 10; i++) {
        assertThat(postFrom(fromFirst, "/api/auth/login").statusCode()).isEqualTo(200);
      }
      assertThat(postFrom(fromFirst, "/api/auth/login").statusCode()).isEqualTo(429);
      assertThat(postFrom(fromSecond, "/api/auth/login").statusCode()).isEqualTo(200);
      assertThat(postFrom(fromFirst, "/api/auth/refresh").statusCode()).isEqualTo(200);
    } finally {
      buckets.removeProxy("login:" + first.getHostAddress()).join();
      buckets.removeProxy("login:" + second.getHostAddress()).join();
    }
    ORDERING.verify(11, postRequestedFor(urlPathEqualTo("/api/auth/login")));
    ORDERING.verify(1, postRequestedFor(urlPathEqualTo("/api/auth/refresh")));
  }

  private static HttpClient clientFrom(java.net.InetAddress address) {
    return HttpClient.newBuilder()
        .version(HttpClient.Version.HTTP_1_1)
        .localAddress(address)
        .build();
  }

  private HttpResponse<String> postFrom(HttpClient client, String path) throws Exception {
    return client.send(
        HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + path))
            .POST(HttpRequest.BodyPublishers.noBody())
            .build(),
        HttpResponse.BodyHandlers.ofString());
  }

  private void verifyRoute(WireMockServer server, String method, String path) throws Exception {
    server.stubFor(any(urlPathEqualTo(path)).willReturn(aResponse().withStatus(200)));
    assertThat(send(method, path, "", true).statusCode()).isEqualTo(200);
    server.verify(
        1,
        "GET".equals(method)
            ? getRequestedFor(urlPathEqualTo(path))
            : postRequestedFor(urlPathEqualTo(path)));
    for (var other : new WireMockServer[] {ORDERING, CATALOG, PAYMENTS}) {
      if (other != server) {
        other.verify(0, anyRequestedFor(urlPathEqualTo(path)));
      }
    }
  }

  private HttpResponse<String> send(String method, String path, String body, boolean authenticated)
      throws Exception {
    return sendWithToken(method, path, body, authenticated ? token() : "");
  }

  private HttpResponse<String> sendWithToken(String method, String path, String body, String token)
      throws Exception {
    var builder =
        HttpRequest.newBuilder(URI.create("http://localhost:" + port + path))
            .method(method, HttpRequest.BodyPublishers.ofString(body));
    if (!token.isEmpty()) {
      builder.header("Authorization", "Bearer " + token);
    }
    return HttpClient.newBuilder()
        .version(HttpClient.Version.HTTP_1_1)
        .build()
        .send(builder.build(), HttpResponse.BodyHandlers.ofString());
  }

  private static String token() throws Exception {
    return GatewaySecurityMatrixIT.signed(
        KEY,
        "https://api.master-acdc.dev",
        "master-acdc-api",
        Instant.parse("2100-01-01T00:00:00Z"));
  }
}
