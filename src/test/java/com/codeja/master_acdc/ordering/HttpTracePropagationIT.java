package com.codeja.master_acdc.ordering;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

class HttpTracePropagationIT extends CheckoutHttpSupport {
  private static final String TRACE_ID = "0123456789abcdef0123456789abcdef";
  private static final String TRACEPARENT = "00-" + TRACE_ID + "-0123456789abcdef-01";

  @Test
  @DisplayName("Creación propaga el identificador por HTTP")
  void should_propagate_trace_id_when_catalog_is_called_during_creation() throws Exception {
    var response =
        mvc.perform(
                org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post(
                        "/api/orders")
                    .contentType(org.springframework.http.MediaType.APPLICATION_JSON)
                    .content(body(1))
                    .header("Authorization", "Bearer " + bearer)
                    .header("traceparent", TRACEPARENT))
            .andReturn();

    assertThat(response.getResponse().getStatus()).isEqualTo(202);
    assertThat(response.getResponse().getHeader("Location")).isNotBlank();
    assertThat(response.getResponse().getHeader("ETag")).isEqualTo("\"1\"");
    var requests =
        wiremock().getServeEvents().stream()
            .map(event -> event.getRequest())
            .filter(request -> request.getUrl().startsWith("/internal/catalog/prices"))
            .toList();
    assertThat(requests).isNotEmpty();
    assertThat(requests.getFirst().getHeader("traceparent")).startsWith("00-" + TRACE_ID + "-");
  }

  @Test
  @DisplayName("Contexto ausente o inválido inicia una traza válida")
  void should_start_valid_trace_when_context_is_invalid() throws Exception {
    var response =
        mvc.perform(
                org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post(
                        "/api/orders")
                    .contentType(org.springframework.http.MediaType.APPLICATION_JSON)
                    .content(body(1))
                    .header("Authorization", "Bearer " + bearer)
                    .header("traceparent", "not-a-traceparent"))
            .andReturn();

    assertThat(response.getResponse().getStatus()).isEqualTo(202);
    var requests =
        wiremock().getServeEvents().stream()
            .map(event -> event.getRequest())
            .filter(request -> request.getUrl().startsWith("/internal/catalog/prices"))
            .toList();
    assertThat(requests).isNotEmpty();
    assertThat(requests.getFirst().getHeader("traceparent"))
        .matches("00-[0-9a-f]{32}-[0-9a-f]{16}-[0-9a-f]{2}")
        .doesNotContain("not-a-traceparent");
  }
}
