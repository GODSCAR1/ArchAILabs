package com.codeja.master_acdc.ordering;

import static org.assertj.core.api.Assertions.assertThat;

import com.codeja.master_acdc.ordering.application.port.HandleCheckoutReplyUseCase;
import com.codeja.master_acdc.ordering.domain.checkout.CheckoutData;
import com.codeja.master_acdc.ordering.domain.checkout.CheckoutPolicy;
import com.codeja.master_acdc.ordering.domain.checkout.CheckoutReply;
import com.codeja.master_acdc.ordering.domain.checkout.CheckoutSaga;
import com.codeja.master_acdc.ordering.domain.model.Order;
import com.codeja.master_acdc.ordering.domain.model.OrderLine;
import java.math.BigDecimal;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.Currency;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.web.server.LocalManagementPort;
import org.springframework.boot.test.web.server.LocalServerPort;

class ServiceMetricsContractIT extends CheckoutHttpSupport {
  private static final Currency EUR = Currency.getInstance("EUR");
  private static final CheckoutPolicy POLICY =
      new CheckoutPolicy(
          Duration.ofSeconds(10),
          Duration.ofSeconds(30),
          Duration.ofSeconds(30),
          Duration.ofSeconds(10),
          Duration.ofSeconds(30));

  @LocalServerPort private int port;
  @LocalManagementPort private int managementPort;

  @Autowired private HandleCheckoutReplyUseCase handleReply;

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
    assertThat(response.body()).contains("application=\"ordering-service\"");
  }

  @Test
  @DisplayName("Scrape identifica cada servicio")
  void should_label_every_series_with_the_service_when_scraped() throws Exception {
    HttpResponse<String> response = get(managementPort, "/actuator/prometheus");

    assertThat(response.statusCode()).isEqualTo(200);
    assertThat(series(response.body()))
        .isNotEmpty()
        .allSatisfy(line -> assertThat(line).contains("application=\"ordering-service\""));
    assertThat(response.body()).doesNotContain("application=\"master-acdc\"");
  }

  @Test
  @DisplayName("El puerto principal no sirve prometheus")
  void should_challenge_when_prometheus_is_requested_on_the_main_port() throws Exception {
    HttpResponse<String> response = get(port, "/actuator/prometheus");

    assertThat(response.statusCode()).isEqualTo(404);
    assertThat(response.headers().firstValue("WWW-Authenticate")).isEmpty();
    assertThat(response.body()).doesNotContain("http_server_requests");
  }

  @Test
  @DisplayName("Otros endpoints de gestión no se exponen")
  void should_return_not_found_when_other_management_endpoints_are_requested() throws Exception {
    for (String endpoint : List.of("/actuator/metrics", "/actuator/env", "/actuator/configprops")) {
      HttpResponse<String> response = get(managementPort, endpoint);

      assertThat(response.statusCode()).as(endpoint).isEqualTo(404);
      assertThat(response.body()).doesNotContain("http_server_requests", "spring.datasource");
    }
  }

  @Test
  @DisplayName("Peticiones producen histogramas utilizables")
  void should_export_server_and_client_histograms_when_traffic_occurs() throws Exception {
    get(port, "/api/orders");
    accepted(1);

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
    assertThat(scrape).contains("name=\"catalog\"");
    assertThat(scrape).contains("hikaricp_connections_active");
    assertThat(scrape).contains("hikaricp_connections_max");
    assertThat(scrape).contains("kafka_consumer_fetch_manager_records_lag_max");
  }

  @Test
  @DisplayName("El gauge suma pendientes y baja tras publicar")
  void should_sum_pending_outboxes_and_decrease_when_published() throws Exception {
    UUID product = UUID.randomUUID();
    UUID saga = UUID.randomUUID();
    insertPending(product, saga);

    assertThat(gauge()).isEqualTo(5.0);

    runSql(
        "update outbox_event set published_at = now() where aggregate_id = '"
            + product
            + "' and aggregate_version = 1");

    assertThat(gauge()).isEqualTo(4.0);
  }

  @Test
  @DisplayName("Scrape de negocio permite las consultas del panel")
  void should_export_business_series_when_transitions_are_confirmed() throws Exception {
    UUID paidSaga = stageCapturing();
    handleReply.handle(new CheckoutReply.PaymentCaptured(paidSaga));
    handleReply.handle(new CheckoutReply.InvoiceIssued(paidSaga));
    UUID rejectedSaga = stageReleasing();
    handleReply.handle(new CheckoutReply.StockReleased(rejectedSaga));

    String scrape = get(managementPort, "/actuator/prometheus").body();

    assertThat(line(scrape, "shop_orders_paid_total")).contains("method=\"card\"");
    assertThat(line(scrape, "shop_payments_rejected_total", "reason=\"PAYMENT_DECLINED\""))
        .contains("method=\"card\"");
    assertThat(scrape).contains("shop_checkout_duration_seconds_bucket");
    assertThat(line(scrape, "shop_checkout_duration_seconds_count")).contains("method=\"card\"");
    assertThat(line(scrape, "shop_checkout_duration_seconds_sum")).isNotBlank();
    assertThat(line(scrape, "shop_outbox_pending")).contains("application=\"ordering-service\"");
    assertThat(scrape).contains("le=\"");
  }

  private UUID stageCapturing() {
    UUID sagaId = UUID.randomUUID();
    Order order = order();
    CheckoutSaga saga = placed(sagaId, order.id());
    saga.on(new CheckoutReply.StockReserved(sagaId), OrderFixtures.NOW);
    saga.pullCommands();
    spiedCheckoutSagas.save(saga, 0);
    return sagaId;
  }

  private UUID stageReleasing() {
    UUID sagaId = UUID.randomUUID();
    Order order = order();
    CheckoutSaga saga = placed(sagaId, order.id());
    saga.on(new CheckoutReply.StockReserved(sagaId), OrderFixtures.NOW);
    saga.on(new CheckoutReply.PaymentDeclined(sagaId), OrderFixtures.NOW);
    saga.pullCommands();
    spiedCheckoutSagas.save(saga, 0);
    return sagaId;
  }

  private Order order() {
    Order order =
        Order.place(
            UUID.randomUUID(),
            List.of(new OrderLine(UUID.randomUUID(), 1)),
            OrderFixtures.CREATION);
    spiedOrders.save(order);
    return order;
  }

  private static CheckoutSaga placed(UUID sagaId, UUID orderId) {
    return CheckoutSaga.place(
        new CheckoutData(
            sagaId,
            orderId,
            List.of(new OrderLine(UUID.randomUUID(), 1)),
            new BigDecimal("10.00"),
            EUR),
        POLICY,
        OrderFixtures.NOW);
  }

  private void insertPending(UUID product, UUID saga) {
    insertOrderingPending(product);
    insertInventoryPending(product, saga);
    insertBillingPending(saga);
    spiedCheckoutSagas.save(
        CheckoutSaga.place(
            new CheckoutData(
                saga,
                order().id(),
                List.of(new OrderLine(product, 1)),
                new BigDecimal("10.00"),
                EUR),
            POLICY,
            OrderFixtures.NOW),
        0);
    runSql(
        "insert into checkout_command_outbox (saga_id, event_id, occurred_at, topic, message)"
            + " values ('"
            + saga
            + "', '"
            + UUID.randomUUID()
            + "', now(), 'inventory.checkout-commands', '{}'::jsonb)");
  }

  private void insertOrderingPending(UUID product) {
    for (int version = 1; version <= 2; version++) {
      runSql(
          "insert into outbox_event (aggregate_id, aggregate_version, event_type, payload,"
              + " occurred_at, message) values ('"
              + product
              + "', "
              + version
              + ", 'order.paid.v1', '{}'::jsonb, now(), '{}'::jsonb)");
    }
    runSql(
        "insert into outbox_event (aggregate_id, aggregate_version, event_type, payload,"
            + " occurred_at) values ('"
            + product
            + "', 3, 'order.paid.v1', '{}'::jsonb, now())");
  }

  private void insertInventoryPending(UUID product, UUID saga) {
    runSql(
        "insert into inventory_stock_outbox (product_id, stock_version, event_id, occurred_at,"
            + " message) values ('"
            + product
            + "', 1, '"
            + UUID.randomUUID()
            + "', now(), '{}'::jsonb)",
        "insert into inventory_checkout_outbox (saga_id, event_id, occurred_at, message)"
            + " values ('"
            + saga
            + "', '"
            + UUID.randomUUID()
            + "', now(), '{}'::jsonb)");
  }

  // Lab S26: ya publicada. El relay de Facturación tiene su planificador activo en los IT y una
  // fila pendiente podía publicarse entre la inserción y el scrape; el conteo de Facturación ya lo
  // prueba OutboxPendingCountIT.
  private void insertBillingPending(UUID saga) {
    runSql(
        "insert into billing_checkout_outbox"
            + " (saga_id, event_id, occurred_at, message, published_at) values ('"
            + saga
            + "', '"
            + UUID.randomUUID()
            + "', now(), '{}'::jsonb, now())");
  }

  private double gauge() throws Exception {
    String line = line(get(managementPort, "/actuator/prometheus").body(), "shop_outbox_pending");
    assertThat(line).isNotBlank();
    return Double.parseDouble(line.substring(line.lastIndexOf(' ') + 1));
  }

  private static String line(String scrape, String name) {
    return line(scrape, name, "");
  }

  private static String line(String scrape, String name, String fragment) {
    return scrape
        .lines()
        .filter(candidate -> candidate.startsWith(name + "{") && candidate.contains(fragment))
        .findFirst()
        .orElse("");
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
