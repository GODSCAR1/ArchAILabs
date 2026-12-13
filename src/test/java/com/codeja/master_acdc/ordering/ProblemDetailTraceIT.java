package com.codeja.master_acdc.ordering;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doThrow;

import com.codeja.master_acdc.IntegrationTest;
import com.codeja.master_acdc.OrderBearer;
import com.codeja.master_acdc.identity.domain.port.AccessTokenIssuer;
import com.codeja.master_acdc.ordering.application.port.OrderSummaryQuery;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.util.UUID;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import tools.jackson.databind.json.JsonMapper;

class ProblemDetailTraceIT extends IntegrationTest {
  private static final String TRACE_ID = "0123456789abcdef0123456789abcdef";
  private static final String TRACEPARENT = "00-" + TRACE_ID + "-0123456789abcdef-01";
  private static final JsonMapper JSON = JsonMapper.builder().build();

  @LocalServerPort private int port;
  @Autowired private AccessTokenIssuer issuer;
  @Autowired private JdbcTemplate jdbc;
  @Autowired private OrderSummaryQuery summaries;

  @Test
  @DisplayName("Error interno provocado devuelve su traza")
  void should_return_trace_id_when_internal_error_is_provoked() throws Exception {
    String bearer = OrderBearer.issue(jdbc, issuer, UUID.randomUUID(), "CUSTOMER");
    doThrow(new IllegalStateException("boom")).when(summaries).findByStatus(any());

    var response =
        HttpClient.newHttpClient()
            .send(
                HttpRequest.newBuilder(
                        URI.create("http://localhost:" + port + "/api/orders?status=PAID"))
                    .header("Authorization", "Bearer " + bearer)
                    .header("traceparent", TRACEPARENT)
                    .GET()
                    .build(),
                HttpResponse.BodyHandlers.ofString());

    assertThat(response.statusCode()).isEqualTo(500);
    assertThat(contentType(response)).startsWith(MediaType.APPLICATION_PROBLEM_JSON_VALUE);
    var problem = JSON.readTree(response.body());
    assertThat(problem.path("type").asText()).isEqualTo("about:blank");
    assertThat(problem.path("traceId").asText()).isEqualTo(TRACE_ID);
    assertThat(problem.path("detail").asText()).isEqualTo("Internal server error");
  }

  @Test
  @DisplayName("Rechazos de seguridad tienen traza")
  void should_return_trace_id_when_security_rejects_request() throws Exception {
    var response =
        HttpClient.newHttpClient()
            .send(
                HttpRequest.newBuilder(URI.create("http://localhost:" + port + "/api/orders"))
                    .header("traceparent", TRACEPARENT)
                    .GET()
                    .build(),
                HttpResponse.BodyHandlers.ofString());

    assertThat(response.statusCode()).isEqualTo(401);
    assertThat(contentType(response)).startsWith(MediaType.APPLICATION_PROBLEM_JSON_VALUE);
    var problem = JSON.readTree(response.body());
    assertThat(problem.path("type").asText())
        .isEqualTo("https://api.master-acdc.dev/problems/unauthorized");
    assertThat(problem.path("traceId").asText()).isEqualTo(TRACE_ID);
    assertThat(response.headers().firstValue("WWW-Authenticate"))
        .hasValueSatisfying(value -> assertThat(value).startsWith("Bearer"));
  }

  private static String contentType(HttpResponse<String> response) {
    return response.headers().firstValue("Content-Type").orElse("");
  }
}
