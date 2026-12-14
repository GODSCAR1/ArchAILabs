package com.codeja.master_acdc;

import static org.assertj.core.api.Assertions.assertThat;

import io.opentelemetry.sdk.logs.export.LogRecordExporter;
import io.opentelemetry.sdk.trace.export.SpanExporter;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.context.ApplicationContext;
import org.springframework.core.env.Environment;
import tools.jackson.databind.json.JsonMapper;

/**
 * Lab S26: los tests trazan (traceparent de entrada, traceId en los errores) sin endpoints OTLP,
 * así que no existe exportador de trazas ni de logs que intente enviar nada a Jaeger o Loki.
 */
class TracingWithoutExportIT extends IntegrationTest {
  private static final String TRACE_ID = "0123456789abcdef0123456789abcdef";
  private static final String TRACEPARENT = "00-" + TRACE_ID + "-0123456789abcdef-01";
  private static final String TRACES = "management.opentelemetry.tracing.export.otlp.endpoint";
  private static final String LOGS = "management.opentelemetry.logging.export.otlp.endpoint";
  private static final JsonMapper JSON = JsonMapper.builder().build();

  @LocalServerPort private int port;
  @Autowired private Environment environment;
  @Autowired private ApplicationContext context;

  @Test
  @DisplayName("Tests trazan sin exportación de red")
  void should_correlate_requests_without_otlp_exporters_when_endpoints_are_absent()
      throws Exception {
    assertThat(environment.containsProperty(TRACES)).isFalse();
    assertThat(environment.containsProperty(LOGS)).isFalse();
    List<Object> exporters = new ArrayList<>();
    exporters.addAll(context.getBeansOfType(SpanExporter.class).values());
    exporters.addAll(context.getBeansOfType(LogRecordExporter.class).values());
    assertThat(exporters).noneMatch(exporter -> exporter.getClass().getName().contains("Otlp"));

    var response =
        HttpClient.newHttpClient()
            .send(
                HttpRequest.newBuilder(URI.create("http://localhost:" + port + "/api/orders"))
                    .header("traceparent", TRACEPARENT)
                    .GET()
                    .build(),
                HttpResponse.BodyHandlers.ofString());

    assertThat(response.statusCode()).isEqualTo(401);
    assertThat(JSON.readTree(response.body()).path("traceId").asText()).isEqualTo(TRACE_ID);
  }
}
