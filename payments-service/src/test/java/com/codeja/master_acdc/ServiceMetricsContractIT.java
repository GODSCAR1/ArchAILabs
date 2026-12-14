package com.codeja.master_acdc;

import static com.github.tomakehurst.wiremock.client.WireMock.aResponse;
import static com.github.tomakehurst.wiremock.client.WireMock.post;
import static com.github.tomakehurst.wiremock.client.WireMock.urlEqualTo;
import static org.assertj.core.api.Assertions.assertThat;

import com.codeja.master_acdc.payments.domain.port.PaymentGateway;
import java.math.BigDecimal;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.web.server.LocalManagementPort;
import org.springframework.boot.test.web.server.LocalServerPort;

class ServiceMetricsContractIT extends IntegrationTest {
  @LocalServerPort private int port;
  @LocalManagementPort private int managementPort;

  @Autowired private PaymentGateway gateway;

  @Test
  @DisplayName("Health público")
  void should_expose_health_when_management_port_is_used() throws Exception {
    HttpResponse<String> response = get(managementPort, "/actuator/health");

    assertThat(response.statusCode()).isEqualTo(200);
    assertThat(response.headers().firstValue("WWW-Authenticate")).isEmpty();
    assertThat(response.body()).doesNotContain("\"details\"");
  }

  @Test
  @DisplayName("Prometheus anónimo solo por el puerto de gestión")
  void should_scrape_prometheus_when_management_port_is_used() throws Exception {
    HttpResponse<String> response = get(managementPort, "/actuator/prometheus");

    assertThat(response.statusCode()).isEqualTo(200);
    assertThat(response.headers().firstValue("WWW-Authenticate")).isEmpty();
    assertThat(response.body()).contains("application=\"payments-service\"");
  }

  @Test
  @DisplayName("Scrape identifica cada servicio")
  void should_label_every_series_with_the_service_when_scraped() throws Exception {
    HttpResponse<String> response = get(managementPort, "/actuator/prometheus");

    assertThat(response.statusCode()).isEqualTo(200);
    assertThat(series(response.body()))
        .isNotEmpty()
        .allSatisfy(line -> assertThat(line).contains("application=\"payments-service\""));
  }

  @Test
  @DisplayName("El puerto principal no sirve prometheus")
  void should_challenge_when_prometheus_is_requested_on_the_main_port() throws Exception {
    HttpResponse<String> response = get(port, "/actuator/prometheus");

    assertThat(response.statusCode()).isEqualTo(401);
    assertThat(response.headers().firstValue("WWW-Authenticate"))
        .hasValueSatisfying(value -> assertThat(value).startsWith("Bearer"));
    assertThat(response.body()).doesNotContain("http_server_requests");
  }

  @Test
  @DisplayName("Otros endpoints de gestión no se exponen")
  void should_return_not_found_when_other_management_endpoints_are_requested() throws Exception {
    for (String endpoint : List.of("/actuator/metrics", "/actuator/env", "/actuator/configprops")) {
      HttpResponse<String> response = get(managementPort, endpoint);

      assertThat(response.statusCode()).as(endpoint).isEqualTo(401);
      assertThat(response.headers().firstValue("WWW-Authenticate")).isNotEmpty();
      assertThat(response.body()).doesNotContain("http_server_requests", "spring.datasource");
    }
  }

  @Test
  @DisplayName("Peticiones producen histogramas utilizables")
  void should_export_server_and_client_histograms_when_traffic_occurs() throws Exception {
    get(port, "/api/payments/authorizations");
    wiremock()
        .register(
            post(urlEqualTo("/payments"))
                .willReturn(
                    aResponse()
                        .withHeader("Content-Type", "application/json")
                        .withBody("{\"status\":\"APPROVED\"}")));
    gateway.capture(UUID.randomUUID(), new BigDecimal("10.00"), "EUR");

    String scrape = get(managementPort, "/actuator/prometheus").body();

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
    String scrape = get(managementPort, "/actuator/prometheus").body();

    assertThat(scrape).contains("resilience4j_circuitbreaker_state");
    assertThat(scrape).contains("name=\"paymentGateway\"");
    assertThat(scrape).contains("resilience4j_retry_calls_total");
    assertThat(scrape).contains("hikaricp_connections_active");
    assertThat(scrape).contains("hikaricp_connections_max");
    assertThat(scrape).contains("kafka_consumer_fetch_manager_records_lag_max");
    assertThat(scrape).contains("client_id=\"consumer-payments-checkout-");
  }

  private HttpResponse<String> get(int targetPort, String path) throws Exception {
    return HttpClient.newHttpClient()
        .send(
            HttpRequest.newBuilder(URI.create("http://localhost:" + targetPort + path))
                .GET()
                .build(),
            HttpResponse.BodyHandlers.ofString());
  }

  /** Líneas de serie del scrape: sin comentarios HELP/TYPE ni líneas en blanco. */
  private static List<String> series(String scrape) {
    return scrape.lines().filter(line -> !line.isBlank() && !line.startsWith("#")).toList();
  }
}
