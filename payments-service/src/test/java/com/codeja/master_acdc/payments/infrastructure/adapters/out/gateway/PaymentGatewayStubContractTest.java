package com.codeja.master_acdc.payments.infrastructure.adapters.out.gateway;

import static com.github.tomakehurst.wiremock.core.WireMockConfiguration.options;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.github.tomakehurst.wiremock.WireMockServer;
import com.github.tomakehurst.wiremock.stubbing.ServeEvent;
import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/** Contrato de la pasarela simulada contra los mismos JSON que monta compose. */
class PaymentGatewayStubContractTest {
  private static final UUID SAGA = UUID.fromString("713be12a-bf25-40d8-9297-309c3f670932");
  private static final HttpClient CLIENT =
      HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(2)).build();

  private static WireMockServer server;

  @BeforeAll
  static void start_gateway() {
    server =
        new WireMockServer(options().dynamicPort().usingFilesUnderDirectory(root().toString()));
    server.start();
  }

  @AfterAll
  static void stop_gateway() {
    server.stop();
  }

  @BeforeEach
  void forget_requests() {
    server.resetRequests();
  }

  @Test
  @DisplayName("Captura aprobada responde 200")
  void should_answer_200_when_capture_is_approved() throws Exception {
    HttpResponse<String> response = capture("10.00");

    assertThat(response.statusCode()).isEqualTo(200);
    assertThat(charged("capture-")).hasSize(1);
  }

  @Test
  @DisplayName("Captura rechazada responde 400")
  void should_answer_400_when_capture_is_declined() throws Exception {
    HttpResponse<String> response = capture("20.00");

    assertThat(response.statusCode()).isEqualTo(400);
    assertThat(charged("capture-")).isEmpty();
  }

  @Test
  @DisplayName("Devolución aceptada responde 200")
  void should_answer_200_when_refund_is_accepted() throws Exception {
    HttpResponse<String> response = refund("10.00");

    assertThat(response.statusCode()).isEqualTo(200);
    assertThat(charged("refund-")).hasSize(1);
  }

  @Test
  @DisplayName("La captura no procesada responde 503 sin cargo")
  void should_answer_503_without_charge_when_capture_is_not_processed() throws Exception {
    HttpResponse<String> response = capture("30.00");

    assertThat(response.statusCode()).isEqualTo(503);
    assertThat(charged("capture-")).isEmpty();
  }

  @Test
  @DisplayName("El cobro sin respuesta registra el cargo")
  void should_record_the_charge_when_capture_gets_no_response() {
    assertThatThrownBy(() -> capture("40.00")).isInstanceOf(IOException.class);

    assertThat(charged("capture-")).hasSize(1);
    assertThat(charged("capture-").getFirst().getResponse().getFault()).isNotNull();
  }

  @Test
  @DisplayName("Los cuatro importes seleccionan sus resultados")
  void should_select_each_result_when_amounts_match() throws Exception {
    assertThat(capture("10.00").statusCode()).isEqualTo(200);
    assertThat(capture("20.00").statusCode()).isEqualTo(400);
    assertThat(capture("30.00").statusCode()).isEqualTo(503);
    assertThatThrownBy(() -> capture("40.00")).isInstanceOf(IOException.class);
    assertThat(capture("50.00").statusCode()).isEqualTo(200);
  }

  private static HttpResponse<String> capture(String amount) throws Exception {
    return post("/payments", "capture-" + SAGA, amount);
  }

  private static HttpResponse<String> refund(String amount) throws Exception {
    return post("/payments/" + SAGA + "/refunds", "refund-" + SAGA, amount);
  }

  private static HttpResponse<String> post(String path, String key, String amount)
      throws Exception {
    HttpRequest request =
        HttpRequest.newBuilder(URI.create(server.baseUrl() + path))
            .header("Content-Type", "application/json")
            .header("Idempotency-Key", key)
            .timeout(Duration.ofSeconds(5))
            .POST(
                HttpRequest.BodyPublishers.ofString(
                    """
                    {"amount":"%s","currency":"COP"}
                    """
                        .formatted(amount)))
            .build();
    return CLIENT.send(request, HttpResponse.BodyHandlers.ofString());
  }

  private static List<ServeEvent> charged(String keyPrefix) {
    return server.getAllServeEvents().stream()
        .filter(
            event -> {
              String key = event.getRequest().getHeader("Idempotency-Key");
              return key != null && key.startsWith(keyPrefix);
            })
        .filter(
            event ->
                event.getResponse().getStatus() == 200 || event.getResponse().getFault() != null)
        .toList();
  }

  private static Path root() {
    Path moduleRelative = Path.of("..", "docker", "payment-gateway-mock");
    if (Files.isDirectory(moduleRelative)) {
      return moduleRelative;
    }
    return Path.of("docker", "payment-gateway-mock");
  }
}
