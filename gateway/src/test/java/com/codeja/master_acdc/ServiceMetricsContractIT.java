package com.codeja.master_acdc;

import static com.github.tomakehurst.wiremock.client.WireMock.aResponse;
import static com.github.tomakehurst.wiremock.client.WireMock.any;
import static com.github.tomakehurst.wiremock.client.WireMock.anyRequestedFor;
import static com.github.tomakehurst.wiremock.client.WireMock.urlPathEqualTo;
import static org.assertj.core.api.Assertions.assertThat;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Instant;
import java.util.List;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.boot.test.web.server.LocalManagementPort;

class ServiceMetricsContractIT extends IntegrationTest {
  @LocalManagementPort private int managementPort;

  @Test
  @DisplayName("Health público")
  void should_expose_health_when_management_port_is_used() throws Exception {
    HttpResponse<String> response = get(managementPort, "/actuator/health", "");

    assertThat(response.statusCode()).isEqualTo(200);
    assertThat(response.headers().firstValue("WWW-Authenticate")).isEmpty();
    assertThat(response.body()).doesNotContain("\"details\"");
  }

  @Test
  @DisplayName("Prometheus anónimo solo por el puerto de gestión")
  void should_scrape_prometheus_when_management_port_is_used() throws Exception {
    HttpResponse<String> response = get(managementPort, "/actuator/prometheus", "");

    assertThat(response.statusCode()).isEqualTo(200);
    assertThat(response.headers().firstValue("WWW-Authenticate")).isEmpty();
    assertThat(response.body()).contains("application=\"gateway\"");
  }

  @Test
  @DisplayName("Scrape identifica cada servicio")
  void should_label_every_series_with_the_service_when_scraped() throws Exception {
    HttpResponse<String> response = get(managementPort, "/actuator/prometheus", "");

    assertThat(response.statusCode()).isEqualTo(200);
    assertThat(series(response.body()))
        .isNotEmpty()
        .allSatisfy(line -> assertThat(line).contains("application=\"gateway\""));
  }

  @Test
  @DisplayName("El puerto principal no sirve prometheus")
  void should_challenge_when_prometheus_is_requested_on_the_main_port() throws Exception {
    HttpResponse<String> response = get(port, "/actuator/prometheus", "");

    assertThat(response.statusCode()).isEqualTo(401);
    assertThat(response.headers().firstValue("WWW-Authenticate"))
        .hasValueSatisfying(value -> assertThat(value).startsWith("Bearer"));
    assertThat(response.body()).doesNotContain("http_server_requests");
  }

  @Test
  @DisplayName("Otros endpoints de gestión no se exponen")
  void should_return_not_found_when_other_management_endpoints_are_requested() throws Exception {
    for (String endpoint : List.of("/actuator/metrics", "/actuator/env", "/actuator/configprops")) {
      HttpResponse<String> response = get(managementPort, endpoint, "");

      assertThat(response.statusCode()).as(endpoint).isEqualTo(401);
      assertThat(response.headers().firstValue("WWW-Authenticate")).isNotEmpty();
      assertThat(response.body()).doesNotContain("http_server_requests", "spring.cloud.gateway");
    }
  }

  @Test
  @DisplayName("Actuator nunca se reenvía")
  void should_not_proxy_actuator_when_authenticated() throws Exception {
    String token = token();
    for (String path :
        new String[] {
          "/actuator/prometheus", "/actuator/health", "/actuator/metrics", "/actuator/env"
        }) {
      HttpResponse<String> response = get(port, path, token);

      assertThat(response.statusCode()).as(path).isEqualTo(404);
      assertThat(response.body()).contains("about:blank");
    }
    for (var server :
        new com.github.tomakehurst.wiremock.WireMockServer[] {ORDERING, CATALOG, PAYMENTS}) {
      server.verify(0, anyRequestedFor(urlPathEqualTo("/actuator/prometheus")));
      server.verify(0, anyRequestedFor(urlPathEqualTo("/actuator/health")));
      server.verify(0, anyRequestedFor(urlPathEqualTo("/actuator/metrics")));
      server.verify(0, anyRequestedFor(urlPathEqualTo("/actuator/env")));
    }
  }

  @Test
  @DisplayName("Peticiones producen histogramas utilizables")
  void should_export_server_and_client_histograms_when_traffic_occurs() throws Exception {
    CATALOG.stubFor(
        any(urlPathEqualTo("/api/products/SKU-1")).willReturn(aResponse().withBody("ok")));
    get(port, "/api/products/SKU-1", "");

    String scrape = get(managementPort, "/actuator/prometheus", "").body();

    assertThat(scrape).contains("http_server_requests_seconds_bucket");
    assertThat(scrape).contains("http_server_requests_seconds_count");
    assertThat(scrape).contains("http_server_requests_seconds_sum");
    assertThat(scrape).contains("http_client_requests_seconds_bucket");
    assertThat(scrape).contains("http_client_requests_seconds_count");
    assertThat(scrape).contains("http_client_requests_seconds_sum");
    assertThat(scrape).contains("le=\"");
  }

  @Test
  @DisplayName("Scrape contiene las dependencias reales")
  void should_export_dependency_series_when_used() throws Exception {
    String scrape = get(managementPort, "/actuator/prometheus", "").body();

    assertThat(scrape).contains("resilience4j_circuitbreaker_state");
    assertThat(scrape).contains("name=\"ordering\"");
    assertThat(scrape).contains("name=\"catalog\"");
    assertThat(scrape).contains("name=\"payments\"");
  }

  private static String token() throws Exception {
    return GatewaySecurityMatrixIT.signed(
        KEY,
        "https://api.master-acdc.dev",
        "master-acdc-api",
        Instant.parse("2100-01-01T00:00:00Z"));
  }

  private HttpResponse<String> get(int targetPort, String path, String token) throws Exception {
    var builder = HttpRequest.newBuilder(URI.create("http://localhost:" + targetPort + path)).GET();
    if (!token.isEmpty()) {
      builder.header("Authorization", "Bearer " + token);
    }
    return HttpClient.newHttpClient().send(builder.build(), HttpResponse.BodyHandlers.ofString());
  }

  /** Líneas de serie del scrape: sin comentarios HELP/TYPE ni líneas en blanco. */
  private static List<String> series(String scrape) {
    return scrape.lines().filter(line -> !line.isBlank() && !line.startsWith("#")).toList();
  }
}
