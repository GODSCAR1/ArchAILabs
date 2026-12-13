package com.codeja.master_acdc;

import static com.github.tomakehurst.wiremock.client.WireMock.aResponse;
import static com.github.tomakehurst.wiremock.client.WireMock.any;
import static com.github.tomakehurst.wiremock.client.WireMock.getRequestedFor;
import static com.github.tomakehurst.wiremock.client.WireMock.matching;
import static com.github.tomakehurst.wiremock.client.WireMock.urlPathEqualTo;
import static org.assertj.core.api.Assertions.assertThat;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

class GatewayTracePropagationIT extends IntegrationTest {
  private static final String TRACE_ID = "0123456789abcdef0123456789abcdef";
  private static final String TRACEPARENT = "00-" + TRACE_ID + "-0123456789abcdef-01";

  @Test
  @DisplayName("Creación propaga el identificador por HTTP")
  void should_propagate_trace_id_when_gateway_proxies_product() throws Exception {
    CATALOG.stubFor(
        any(urlPathEqualTo("/api/products/SKU-1")).willReturn(aResponse().withBody("ok")));

    var response = get(TRACEPARENT);

    assertThat(response.statusCode()).isEqualTo(200);
    CATALOG.verify(
        1,
        getRequestedFor(urlPathEqualTo("/api/products/SKU-1"))
            .withHeader("traceparent", matching("00-" + TRACE_ID + "-.*")));
  }

  @Test
  @DisplayName("Contexto ausente o inválido inicia una traza válida")
  void should_start_valid_trace_when_gateway_context_is_invalid() throws Exception {
    CATALOG.stubFor(
        any(urlPathEqualTo("/api/products/SKU-1")).willReturn(aResponse().withBody("ok")));

    var response = get("not-a-traceparent");

    assertThat(response.statusCode()).isEqualTo(200);
    var requests = CATALOG.findAll(getRequestedFor(urlPathEqualTo("/api/products/SKU-1")));
    assertThat(requests).isNotEmpty();
    assertThat(requests.getFirst().getHeader("traceparent"))
        .matches("00-[0-9a-f]{32}-[0-9a-f]{16}-[0-9a-f]{2}")
        .doesNotContain("not-a-traceparent");
  }

  private HttpResponse<String> get(String traceparent) throws Exception {
    return HttpClient.newHttpClient()
        .send(
            HttpRequest.newBuilder(URI.create("http://localhost:" + port + "/api/products/SKU-1"))
                .header("traceparent", traceparent)
                .GET()
                .build(),
            HttpResponse.BodyHandlers.ofString());
  }
}
