package com.codeja.master_acdc.ordering;

import static com.github.tomakehurst.wiremock.client.WireMock.aResponse;
import static com.github.tomakehurst.wiremock.client.WireMock.get;
import static com.github.tomakehurst.wiremock.client.WireMock.getRequestedFor;
import static com.github.tomakehurst.wiremock.client.WireMock.urlPathEqualTo;
import static org.assertj.core.api.Assertions.assertThat;

import com.codeja.master_acdc.IntegrationTest;
import com.codeja.master_acdc.OrderBearer;
import com.codeja.master_acdc.identity.domain.port.AccessTokenIssuer;
import com.codeja.master_acdc.ordering.application.PrepareOrderService;
import com.codeja.master_acdc.ordering.application.port.OrderDetail;
import com.codeja.master_acdc.ordering.application.port.PlaceOrderCommand;
import com.codeja.master_acdc.ordering.domain.model.OrderAmount;
import com.codeja.master_acdc.ordering.domain.model.OrderStatus;
import com.codeja.master_acdc.ordering.domain.model.RequestedOrderLine;
import com.codeja.master_acdc.ordering.domain.port.FindProductNames;
import com.github.tomakehurst.wiremock.http.Fault;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.oauth2.jwt.JwtDecoder;
import org.springframework.security.oauth2.server.resource.authentication.JwtAuthenticationToken;
import org.springframework.transaction.support.TransactionSynchronizationManager;

@ExtendWith(OutputCaptureExtension.class)
class CatalogProductNamesAdapterIT extends IntegrationTest {
  @Autowired private JdbcTemplate jdbc;
  @Autowired private AccessTokenIssuer issuer;
  @Autowired private JwtDecoder decoder;
  @Autowired private FindProductNames products;

  @AfterEach
  void clearAuthentication() {
    SecurityContextHolder.clearContext();
  }

  @Test
  @DisplayName("El adaptador reenvía el JWT y devuelve los nombres encontrados")
  void should_return_names_when_catalog_responds() {
    String bearer = authenticate();
    UUID id = UUID.randomUUID();
    stub(200, "[{\"id\":\"" + id + "\",\"sku\":\"SKU\",\"name\":\"Nombre\"}]");
    assertThat(products.findByIds(List.of(id, UUID.randomUUID()))).contains(Map.of(id, "Nombre"));
    wiremock()
        .verifyThat(
            1,
            getRequestedFor(urlPathEqualTo("/internal/catalog/products"))
                .withHeader(
                    "Authorization",
                    com.github.tomakehurst.wiremock.client.WireMock.equalTo("Bearer " + bearer)));
  }

  @Test
  @DisplayName("Identificadores duplicados y nombres nulos no rompen la consulta")
  void should_keep_first_product_when_ids_repeat_and_names_are_null() {
    authenticate();
    UUID first = UUID.randomUUID();
    UUID missing = UUID.randomUUID();
    stub(
        200,
        "[{\"id\":\""
            + first
            + "\",\"sku\":\"S1\",\"name\":\"Primero\"},"
            + "{\"id\":\""
            + first
            + "\",\"sku\":\"S2\",\"name\":\"Segundo\"},"
            + "{\"id\":\""
            + missing
            + "\",\"sku\":\"S3\",\"name\":null},"
            + "{\"id\":\""
            + missing
            + "\",\"sku\":\"S4\",\"name\":\"Ignorado\"}]");
    assertThat(products.findByIds(List.of(first, missing))).contains(Map.of(first, "Primero"));
  }

  @Test
  @DisplayName("Errores HTTP registran nivel y estado sin cuerpos ni credenciales")
  void should_log_safely_when_catalog_returns_client_or_server_error(CapturedOutput output) {
    String bearer = authenticate();
    UUID id = UUID.randomUUID();
    stub(401, "{\"detail\":\"private-client-marker\"}");
    assertThat(products.findByIds(List.of(id))).isEmpty();
    stub(503, "{\"detail\":\"private-server-marker\"}");
    assertThat(products.findByIds(List.of(id))).isEmpty();
    assertThat(output)
        .contains("ERROR", "Catalog product names request failed: HTTP 401")
        .contains("WARN", "Catalog product names unavailable: HTTP 503")
        .doesNotContain("private-client-marker", "private-server-marker", bearer);
  }

  @Test
  @DisplayName("Fallos de transporte registran el tipo sin credenciales")
  void should_log_failure_type_when_catalog_connection_resets(CapturedOutput output) {
    String bearer = authenticate();
    wiremock()
        .register(
            get(urlPathEqualTo("/internal/catalog/products"))
                .atPriority(1)
                .willReturn(aResponse().withFault(Fault.CONNECTION_RESET_BY_PEER)));
    assertThat(products.findByIds(List.of(UUID.randomUUID()))).isEmpty();
    assertThat(output)
        .contains("WARN", "Catalog product names unavailable: ResourceAccessException")
        .doesNotContain(bearer);
  }

  @Test
  @DisplayName("Los errores HTTP dejan la captura de nombres incompleta")
  void should_report_unavailable_when_catalog_returns_errors() {
    authenticate();
    UUID id = UUID.randomUUID();
    for (int status : List.of(404, 400, 403, 500, 503)) {
      stub(status, "{\"type\":\"https://api.master-acdc.dev/problems/product-not-found\"}");
      assertThat(products.findByIds(List.of(id))).isEmpty();
    }
  }

  @Test
  @DisplayName("La lentitud y la conexión reiniciada dejan la captura incompleta")
  void should_report_unavailable_when_transport_fails() {
    authenticate();
    UUID id = UUID.randomUUID();
    wiremock()
        .register(
            get(urlPathEqualTo("/internal/catalog/products"))
                .atPriority(1)
                .willReturn(aResponse().withFault(Fault.CONNECTION_RESET_BY_PEER)));
    assertThat(products.findByIds(List.of(id))).isEmpty();
    wiremock()
        .register(
            get(urlPathEqualTo("/internal/catalog/products"))
                .atPriority(1)
                .willReturn(aResponse().withStatus(200).withFixedDelay(3000)));
    long start = System.nanoTime();
    assertThat(products.findByIds(List.of(id))).isEmpty();
    assertThat(Duration.ofNanos(System.nanoTime() - start)).isLessThan(Duration.ofMillis(2500));
  }

  private String authenticate() {
    String bearer = OrderBearer.issue(jdbc, issuer, UUID.randomUUID(), "CUSTOMER");
    SecurityContextHolder.getContext()
        .setAuthentication(new JwtAuthenticationToken(decoder.decode(bearer), List.of()));
    return bearer;
  }

  private void stub(int status, String body) {
    wiremock()
        .register(
            get(urlPathEqualTo("/internal/catalog/products"))
                .atPriority(1)
                .willReturn(
                    aResponse()
                        .withStatus(status)
                        .withHeader("Content-Type", "application/json")
                        .withBody(body)));
  }

  @Test
  @DisplayName("La consulta remota se realiza fuera de la transacción")
  void should_call_catalog_outside_transaction_when_capturing_creation_names() {
    authenticate();
    UUID product = UUID.randomUUID();
    stub(200, "[{\"id\":\"" + product + "\",\"sku\":\"S\",\"name\":\"Capturado\"}]");
    var service =
        new PrepareOrderService(
            prepared -> {
              assertThat(prepared.creation().productNames()).containsEntry(product, "Capturado");
              return new OrderDetail(
                  UUID.randomUUID(), OrderStatus.PENDING, prepared.lines(), 1, false);
            },
            ids -> {
              assertThat(TransactionSynchronizationManager.isActualTransactionActive()).isFalse();
              return products.findByIds(ids);
            },
            customer -> java.util.Optional.of("Ana"),
            Clock.fixed(Instant.parse("2026-12-01T10:00:00Z"), ZoneOffset.UTC),
            lines -> new OrderAmount(java.math.BigDecimal.valueOf(200), false));
    assertThat(
            service
                .create(
                    new PlaceOrderCommand(
                        UUID.randomUUID(), List.of(new RequestedOrderLine(product, 2))))
                .lines())
        .hasSize(1);
  }
}
