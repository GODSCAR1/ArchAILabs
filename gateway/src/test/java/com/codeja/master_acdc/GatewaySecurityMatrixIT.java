package com.codeja.master_acdc;

import static com.github.tomakehurst.wiremock.client.WireMock.aResponse;
import static com.github.tomakehurst.wiremock.client.WireMock.any;
import static com.github.tomakehurst.wiremock.client.WireMock.urlPathMatching;
import static org.assertj.core.api.Assertions.assertThat;

import com.nimbusds.jose.JWSAlgorithm;
import com.nimbusds.jose.JWSHeader;
import com.nimbusds.jose.crypto.RSASSASigner;
import com.nimbusds.jose.jwk.RSAKey;
import com.nimbusds.jwt.JWTClaimsSet;
import com.nimbusds.jwt.PlainJWT;
import com.nimbusds.jwt.SignedJWT;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Instant;
import java.util.Date;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Value;

class GatewaySecurityMatrixIT extends IntegrationTest {
  // Lab S26: health vive en el puerto de gestión (management.server.port=0 en los IT), no en el
  // principal.
  @Value("${local.management.port}")
  int managementPort;

  private static final String[][] ROUTES = {
    {"GET", "/actuator/health"},
    {"GET", "/api/products/SKU-1"},
    {"POST", "/api/auth/register"},
    {"POST", "/api/auth/login"},
    {"POST", "/api/auth/refresh"},
    {"POST", "/api/auth/logout"},
    {"POST", "/api/auth/password-reset/request"},
    {"POST", "/api/auth/password-reset/confirm"},
    {"POST", "/api/orders"},
    {"POST", "/api/products"},
    {"POST", "/api/products/SKU-1/reservations"},
    {"POST", "/api/payments/authorizations"},
    {"GET", "/api/admin/users"},
    {"GET", "/api/users/me"},
    {"GET", "/api/auth/private"},
    {"GET", "/api/categories"}
  };

  @BeforeEach
  void resetRequests() {
    ORDERING.resetRequests();
    CATALOG.resetRequests();
    PAYMENTS.resetRequests();
  }

  @Test
  @DisplayName("Matriz de rutas públicas")
  void should_return_health_when_request_is_anonymous() throws Exception {
    ORDERING.stubFor(any(urlPathMatching("/api/.*")).willReturn(aResponse().withStatus(200)));
    CATALOG.stubFor(any(urlPathMatching("/api/.*")).willReturn(aResponse().withStatus(200)));
    var valid =
        signed(
            KEY,
            "https://api.master-acdc.dev",
            "master-acdc-api",
            Instant.parse("2100-01-01T00:00:00Z"));
    for (int i = 0; i < 8; i++) {
      for (var token : new String[] {"", valid}) {
        var response = i == 0 ? send(managementPort, ROUTES[i], token) : send(ROUTES[i], token);
        assertThat(response.statusCode()).isEqualTo(200);
        assertThat(response.headers().allValues("Set-Cookie")).isEmpty();
      }
    }
  }

  @Test
  @DisplayName("Pedido anónimo se rechaza antes del proxy")
  void should_reject_order_when_anonymous() throws Exception {
    var request =
        HttpRequest.newBuilder(URI.create("http://localhost:" + port + "/api/orders"))
            .header("X-Customer-Id", "other")
            .header("X-Roles", "ADMIN")
            .header("Cookie", "session=untrusted")
            .POST(HttpRequest.BodyPublishers.noBody())
            .build();
    assertUnauthorized(
        HttpClient.newHttpClient().send(request, HttpResponse.BodyHandlers.ofString()));
    assertNoBusinessCalls();
  }

  @Test
  @DisplayName("Matriz de tokens inválidos en cada ruta")
  void should_reject_invalid_tokens_when_request_targets_public_or_private_route()
      throws Exception {
    var invalid =
        new String[] {
          signed(
              KEY,
              "https://api.master-acdc.dev",
              "master-acdc-api",
              Instant.parse("2020-01-01T00:00:00Z")),
          signed(
              createKey(),
              "https://api.master-acdc.dev",
              "master-acdc-api",
              Instant.parse("2100-01-01T00:00:00Z")),
          signed(
              KEY,
              "https://wrong.example",
              "master-acdc-api",
              Instant.parse("2100-01-01T00:00:00Z")),
          signed(
              KEY,
              "https://api.master-acdc.dev",
              "catalog-service",
              Instant.parse("2100-01-01T00:00:00Z")),
          signed(KEY, "https://api.master-acdc.dev", null, Instant.parse("2100-01-01T00:00:00Z")),
          unsigned()
        };
    for (var route : ROUTES) {
      for (var value : invalid) {
        assertUnauthorized(send(route, value));
      }
    }
    assertNoBusinessCalls();
  }

  @Test
  @DisplayName("Matriz de rutas privadas")
  void should_reject_private_routes_when_anonymous() throws Exception {
    for (int i = 8; i < ROUTES.length; i++) {
      assertUnauthorized(send(ROUTES[i], ""));
    }
    assertNoBusinessCalls();
    ORDERING.stubFor(any(urlPathMatching("/api/.*")).willReturn(aResponse().withStatus(200)));
    CATALOG.stubFor(any(urlPathMatching("/api/.*")).willReturn(aResponse().withStatus(200)));
    PAYMENTS.stubFor(any(urlPathMatching("/api/.*")).willReturn(aResponse().withStatus(200)));
    var valid =
        signed(
            KEY,
            "https://api.master-acdc.dev",
            "master-acdc-api",
            Instant.parse("2100-01-01T00:00:00Z"));
    for (int i = 8; i < ROUTES.length; i++) {
      var response = send(ROUTES[i], valid);
      assertThat(response.statusCode()).isEqualTo(i == ROUTES.length - 1 ? 404 : 200);
      assertThat(response.headers().allValues("Set-Cookie")).isEmpty();
      if (i == ROUTES.length - 1) {
        assertThat(response.body()).contains("about:blank");
      }
    }
  }

  private HttpResponse<String> send(String[] route, String token) throws Exception {
    return send(port, route, token);
  }

  private HttpResponse<String> send(int targetPort, String[] route, String token) throws Exception {
    var request =
        HttpRequest.newBuilder(URI.create("http://localhost:" + targetPort + route[1]))
            .method(route[0], HttpRequest.BodyPublishers.noBody());
    if (!token.isEmpty()) {
      request.header("Authorization", "Bearer " + token);
    }
    return HttpClient.newHttpClient().send(request.build(), HttpResponse.BodyHandlers.ofString());
  }

  private static void assertNoBusinessCalls() {
    assertThat(CATALOG.getAllServeEvents()).isEmpty();
    assertThat(PAYMENTS.getAllServeEvents()).isEmpty();
    assertThat(ORDERING.getAllServeEvents())
        .allSatisfy(
            event -> assertThat(event.getRequest().getUrl()).isEqualTo("/.well-known/jwks.json"));
  }

  private static void assertUnauthorized(HttpResponse<String> response) {
    assertThat(response.statusCode()).isEqualTo(401);
    assertThat(response.headers().allValues("Set-Cookie")).isEmpty();
    assertThat(response.headers().firstValue("WWW-Authenticate")).hasValue("Bearer");
    assertThat(response.headers().firstValue("Content-Type"))
        .hasValueSatisfying(value -> assertThat(value).startsWith("application/problem+json"));
    assertThat(response.body())
        .contains("unauthorized", "\"title\"", "\"status\":401", "\"detail\"", "\"instance\"");
  }

  // Revisión humana: token sin firma (alg "none") con claims válidos; el decoder solo admite RS256.
  static String unsigned() {
    var claims =
        new JWTClaimsSet.Builder()
            .issuer("https://api.master-acdc.dev")
            .subject("user")
            .audience("master-acdc-api")
            .expirationTime(Date.from(Instant.parse("2100-01-01T00:00:00Z")))
            .build();
    return new PlainJWT(claims).serialize();
  }

  static String signed(RSAKey key, String issuer, String audience, Instant expiry)
      throws Exception {
    return signedForSubject(key, issuer, audience, expiry, "user");
  }

  static String signedForSubject(
      RSAKey key, String issuer, String audience, Instant expiry, String subject) throws Exception {
    var claims =
        new JWTClaimsSet.Builder()
            .issuer(issuer)
            .subject(subject)
            .audience(audience)
            .expirationTime(Date.from(expiry))
            .build();
    var token =
        new SignedJWT(
            new JWSHeader.Builder(JWSAlgorithm.RS256).keyID(key.getKeyID()).build(), claims);
    token.sign(new RSASSASigner(key));
    return token.serialize();
  }
}
