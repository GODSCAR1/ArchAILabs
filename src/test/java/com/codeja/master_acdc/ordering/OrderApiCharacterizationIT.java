package com.codeja.master_acdc.ordering;

import static com.github.tomakehurst.wiremock.client.WireMock.urlEqualTo;
import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;

import com.codeja.master_acdc.OrderBearer;
import com.codeja.master_acdc.identity.domain.port.AccessTokenIssuer;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.skyscreamer.jsonassert.JSONCompareMode;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.MediaType;
import org.springframework.test.json.JsonAssert;
import org.springframework.test.json.JsonContent;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.assertj.MockMvcTester;
import org.springframework.test.web.servlet.assertj.MvcTestResult;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;

class OrderApiCharacterizationIT extends CheckoutSupport {
  private final UUID customer = UUID.randomUUID();
  private final UUID order = UUID.randomUUID();
  private final UUID product = UUID.randomUUID();
  @Autowired private MockMvc mvc;
  @Autowired private AccessTokenIssuer issuer;
  private MockMvcTester tester;
  private String customerToken;

  @BeforeEach
  void prepare_order() {
    tester = MockMvcTester.create(mvc);
    customerToken = token(customer, "CUSTOMER");
    jdbc.update(
        """
        insert into orders (id, customer_id, status, payment_amount)
        values (?, ?, 'PENDING', 100)
        """,
        order,
        customer);
    jdbc.update(
        """
        insert into order_lines (order_id, product_id, quantity) values (?, ?, 3)
        """,
        order,
        product);
    jdbc.update("insert into stock (product_id, available) values (?, 7)", product);
    stubPrices(
        """
        [{"id":"%s","sku":"SKU","amount":100}]
        """
            .formatted(product));
  }

  @Test
  @DisplayName("Creación aceptada devuelve PENDING y Location")
  void should_return_pending_and_location_when_order_is_accepted() throws Exception {
    MvcTestResult result = perform(post("/api/orders"), customerToken, lines(2));
    UUID created = jdbc.queryForObject("select id from orders where id <> ?", UUID.class, order);
    assertJson(result, 202, orderJson(created, "PENDING", 2));
    assertThat(result.getResponse().getHeader("Location")).isEqualTo("/api/orders/" + created);
    assertThat(result.getResponse().getHeader("ETag")).isEqualTo("\"1\"");
    assertThat(available(product)).isEqualTo(7);
    assertStartedCheckout(created);
  }

  @Test
  @DisplayName("Listado devuelve solo los pedidos propios")
  void should_return_owned_summaries_when_listing_orders() {
    projectFixtureOrders(java.util.Map.of(product, "Producto"));
    assertJson(
        perform(get("/api/orders").param("status", "PENDING"), customerToken, null),
        200,
        """
        [{"id":"%s","customerName":"Order fixture","lineCount":1,"totalUnits":3}]
        """
            .formatted(order));
    assertJson(
        perform(
            get("/api/orders").param("status", "PENDING"),
            token(UUID.randomUUID(), "CUSTOMER"),
            null),
        200,
        "[]");
  }

  @Test
  @DisplayName("Detalle devuelve todas las líneas")
  void should_return_order_when_owner_requests_detail() {
    projectFixtureOrders(java.util.Map.of(product, "Producto"));
    wiremock()
        .register(
            com.github.tomakehurst.wiremock.client.WireMock.get(
                    com.github.tomakehurst.wiremock.client.WireMock.urlPathEqualTo(
                        "/internal/catalog/products"))
                .willReturn(
                    com.github.tomakehurst.wiremock.client.WireMock.okJson(
                        "[{\"id\":\"" + product + "\",\"sku\":\"SKU\",\"name\":\"Producto\"}]")));
    assertJson(
        perform(get("/api/orders/{id}", order), customerToken, null),
        200,
        """
        {"id":"%s","status":"PENDING","lines":[{"productId":"%s","quantity":3,
        "productName":"Producto"}],"catalogAvailable":true}
        """
            .formatted(order, product));
  }

  @ParameterizedTest
  @ValueSource(strings = {"PENDING", "PAID", "CANCELLED", "REFUNDED"})
  @DisplayName("Caracterización de lista y detalle en cuatro estados no cambia")
  void should_preserve_list_and_detail_json_when_order_has_each_status(String state) {
    jdbc.update("update orders set status = ? where id = ?", state, order);
    projectFixtureOrders(java.util.Map.of(product, "Producto"));
    wiremock()
        .register(
            com.github.tomakehurst.wiremock.client.WireMock.get(
                    com.github.tomakehurst.wiremock.client.WireMock.urlPathEqualTo(
                        "/internal/catalog/products"))
                .willReturn(
                    com.github.tomakehurst.wiremock.client.WireMock.okJson(
                        "[{\"id\":\"" + product + "\",\"sku\":\"SKU\",\"name\":\"Producto\"}]")));
    assertJson(
        perform(get("/api/orders").param("status", state), customerToken, null),
        200,
        """
        [{"id":"%s","customerName":"Order fixture","lineCount":1,"totalUnits":3}]
        """
            .formatted(order));
    assertJson(
        perform(get("/api/orders/{id}", order), customerToken, null),
        200,
        """
        {"id":"%s","status":"%s","lines":[{"productId":"%s","quantity":3,
        "productName":"Producto"}],"catalogAvailable":true}
        """
            .formatted(order, state, product));
    assertThat(
            jdbc.queryForObject(
                "select available from stock where product_id = ?", Integer.class, product))
        .isEqualTo(7);
    assertThat(jdbc.queryForObject("select status from orders where id = ?", String.class, order))
        .isEqualTo(state);
  }

  @Test
  @DisplayName("Cancelación legada devuelve el pedido cancelado")
  void should_return_cancelled_order_when_legacy_owner_cancels() {
    assertJson(
        perform(post("/api/orders/{id}/cancellation", order), customerToken, null),
        200,
        orderJson(order, "CANCELLED", 3));
  }

  @Test
  @DisplayName("La respuesta de cobro escribe la confirmación completa en el outbox")
  void should_write_confirmation_event_when_checkout_reply_is_accepted() throws Exception {
    UUID second = UUID.randomUUID();
    jdbc.update("insert into stock (product_id, available) values (?, 5)", second);
    stubPrices(
        """
        [{"id":"%s","sku":"SKU","amount":100},{"id":"%s","sku":"SECOND","amount":100}]
        """
            .formatted(product, second));
    String body =
        """
        {"lines":[{"productId":"%s","quantity":3},{"productId":"%s","quantity":2}]}
        """
            .formatted(product, second);
    MvcTestResult accepted = perform(post("/api/orders"), customerToken, body);
    UUID created = jdbc.queryForObject("select id from orders where id <> ?", UUID.class, order);
    assertJsonIgnoringArrayOrder(
        accepted,
        202,
        """
        {"id":"%s","status":"PENDING","lines":[
          {"productId":"%s","quantity":3},{"productId":"%s","quantity":2}]}
        """
            .formatted(created, product, second));
    settleCheckout();
    assertThat(sagaState(created)).isEqualTo("CAPTURING_PAYMENT");
    assertThat(available(product)).isEqualTo(4);
    assertThat(available(second)).isEqualTo(3);
    sendReply(CheckoutKafka.paymentCaptured(created), created);
    settleCheckout();
    assertThat(orderStatus(created)).isEqualTo("PAID");
    assertThat(
            jdbc.queryForObject("select version from orders where id = ?", Integer.class, created))
        .isEqualTo(2);
    assertSingleOutboxRow(created, product, second);
    wiremock()
        .verifyThat(
            0,
            com.github.tomakehurst.wiremock.client.WireMock.postRequestedFor(
                urlEqualTo("/authorizations")));
  }

  // ADR 0020: la confirmación escribe historial; solo Inventario publica los cambios de stock.
  private void assertSingleOutboxRow(UUID created, UUID... productIds) {
    var rows =
        jdbc.query(
            """
            select aggregate_id, message::text as message, occurred_at from outbox_event
            where aggregate_id = ? and event_type = 'order.confirmed.v1'
            """,
            (row, index) ->
                new OutboxRow(
                    row.getObject("aggregate_id", UUID.class),
                    row.getString("message"),
                    row.getTimestamp("occurred_at") != null),
            created);
    assertThat(rows).hasSize(1);
    assertThat(rows.getFirst().orderId()).isEqualTo(created);
    assertThat(rows.getFirst().message()).isNotNull();
    for (UUID productId : productIds) {
      assertThat(rows.getFirst().message()).contains(productId.toString());
    }
    assertThat(rows.getFirst().hasOccurredAt()).isTrue();
    var message =
        tools.jackson.databind.json.JsonMapper.builder()
            .build()
            .readTree(rows.getFirst().message());
    assertThat(message.path("aggregateVersion").asInt()).isEqualTo(2);
    assertThat(message.path("type").asString()).isEqualTo("OrderConfirmed");
    assertThat(message.path("orderId").asString()).isEqualTo(created.toString());
    assertThat(new JsonContent(message.path("payload").toString()))
        .isEqualTo(
            """
            {"fromStatus":"PENDING","toStatus":"PAID","fixedAmount":500.00,"lines":[
              {"productId":"%s","quantity":3},{"productId":"%s","quantity":2}]}
            """
                .formatted(productIds[0], productIds[1]),
            JsonAssert.comparator(JSONCompareMode.NON_EXTENSIBLE));
  }

  @Test
  @DisplayName("Reembolso devuelve el pedido reembolsado")
  void should_return_refunded_order_when_support_refunds_paid_order() {
    jdbc.update("update orders set status = 'PAID' where id = ?", order);
    assertJson(
        perform(post("/api/orders/{id}/refund", order), token(null, "SUPPORT"), null),
        200,
        orderJson(order, "REFUNDED", 3));
  }

  @ParameterizedTest
  @CsvSource({
    "POST, /api/orders, CUSTOMER",
    "GET, /api/orders, CUSTOMER",
    "GET, /api/orders/00000000-0000-0000-0000-000000000001, CUSTOMER",
    "POST, /api/orders/00000000-0000-0000-0000-000000000001/cancellation, CUSTOMER",
    "POST, /api/orders/00000000-0000-0000-0000-000000000001/refund, SUPPORT"
  })
  @DisplayName("Cada endpoint rechaza solicitudes sin token o sin permiso")
  void should_return_security_problem_when_token_is_missing_or_role_lacks_permission(
      String method, String path, String allowedRole) {
    String body = "/api/orders".equals(path) && "POST".equals(method) ? lines(1) : null;
    assertProblem(request(method, path, null, body), 401, "unauthorized", "unauthorized", path);
    String role = "SUPPORT".equals(allowedRole) ? "CUSTOMER" : "CATALOG_MANAGER";
    assertProblem(
        request(method, path, token(UUID.randomUUID(), role), body),
        403,
        "forbidden",
        "forbidden",
        path);
  }

  @ParameterizedTest
  @CsvSource({"GET, ''", "POST, /cancellation"})
  @DisplayName("Un pedido ajeno no revela su existencia")
  void should_hide_foreign_order_when_customer_accesses_it(String method, String suffix) {
    String path = "/api/orders/" + order + suffix;
    assertProblem(
        request(method, path, token(UUID.randomUUID(), "CUSTOMER"), null),
        404,
        "order-not-found",
        "order not found: " + order,
        path);
  }

  @ParameterizedTest
  @CsvSource({
    "'{\"lines\":[]}', empty-order, order must have at least one line",
    "'{\"lines\":[{\"quantity\":1}]}', invalid-line, product id must not be null"
  })
  @DisplayName("La creación devuelve errores de validación completos")
  void should_return_validation_problem_when_order_lines_are_invalid(
      String body, String slug, String detail) {
    assertProblem(
        perform(post("/api/orders"), customerToken, body), 422, slug, detail, "/api/orders");
  }

  @Test
  @DisplayName("La creación rechaza cantidades y duplicados inválidos")
  void should_return_validation_problems_when_quantity_or_products_are_invalid() {
    assertProblem(
        perform(post("/api/orders"), customerToken, lines(0)),
        422,
        "invalid-quantity",
        "quantity must be greater than 0",
        "/api/orders");
    String line = "{\"productId\":\"" + product + "\",\"quantity\":1}";
    assertProblem(
        perform(post("/api/orders"), customerToken, "{\"lines\":[" + line + "," + line + "]}"),
        422,
        "duplicate-product",
        "product repeated: " + product,
        "/api/orders");
  }

  @Test
  @DisplayName("Listado informa de status y ordenación inválidos")
  void should_return_listing_problem_when_criteria_are_invalid() {
    assertProblem(
        perform(get("/api/orders"), customerToken, null),
        400,
        "missing-order-status",
        "order status is required",
        "/api/orders");
    assertProblem(
        perform(get("/api/orders").param("status", "INVALID"), customerToken, null),
        400,
        "invalid-order-status",
        "invalid order status: INVALID",
        "/api/orders");
    assertProblem(
        perform(
            get("/api/orders").param("status", "PENDING").param("sort", "bad"),
            customerToken,
            null),
        400,
        "invalid-order-sort",
        "Ordenación de pedidos no válida",
        "/api/orders");
  }

  @Test
  @DisplayName("Cambios de estado inválidos devuelven conflictos completos")
  void should_return_conflict_problem_when_order_state_rejects_action() {
    jdbc.update("update orders set status = 'SHIPPED' where id = ?", order);
    String cancellation = "/api/orders/" + order + "/cancellation";
    assertProblem(
        request("POST", cancellation, customerToken, null),
        409,
        "order-not-cancellable",
        "order not cancellable: " + order + " in status SHIPPED",
        cancellation);
    jdbc.update("update orders set status = 'PAID' where id = ?", order);
    assertProblem(
        request("POST", cancellation, customerToken, null),
        409,
        "order-not-cancellable",
        "order not cancellable: " + order + " in status PAID",
        cancellation);
    jdbc.update("update orders set status = 'PENDING' where id = ?", order);
    String refund = "/api/orders/" + order + "/refund";
    assertProblem(
        request("POST", refund, token(null, "SUPPORT"), null),
        409,
        "order-not-refundable",
        "order not refundable: " + order,
        refund);
  }

  @Test
  @DisplayName("Precio ausente impide crear el pedido")
  void should_reject_creation_when_product_price_is_missing() {
    stubPrices("[]");
    String path = "/api/orders";
    assertProblem(
        request("POST", path, customerToken, lines(2)),
        422,
        "payment-price-unavailable",
        "payment price unavailable",
        path);
    assertThat(jdbc.queryForList("select id from orders", UUID.class)).containsExactly(order);
    assertThat(orderStatus(order)).isEqualTo("PENDING");
    assertThat(available(product)).isEqualTo(7);
    assertThat(jdbc.queryForObject("select count(*) from checkout_saga", Integer.class)).isZero();
  }

  private void stubPrices(String prices) {
    wiremock()
        .register(
            com.github.tomakehurst.wiremock.client.WireMock.get(
                    com.github.tomakehurst.wiremock.client.WireMock.urlPathEqualTo(
                        "/internal/catalog/prices"))
                .willReturn(com.github.tomakehurst.wiremock.client.WireMock.okJson(prices)));
  }

  private void assertStartedCheckout(UUID created) throws Exception {
    var stored = spiedCheckoutSagas.loadByOrderId(created).orElseThrow();
    assertThat(stored.version()).isEqualTo(1);
    assertThat(stored.saga().sagaId()).isEqualTo(created);
    assertThat(stored.saga().orderId()).isEqualTo(created);
    assertThat(stored.saga().total()).isEqualByComparingTo("200.00");
    assertThat(stored.saga().currency().getCurrencyCode()).isEqualTo("COP");
    assertThat(stored.saga().lines())
        .containsExactly(new com.codeja.master_acdc.ordering.domain.model.OrderLine(product, 2));
    assertThat(sagaState(created)).isEqualTo("RESERVING_STOCK");
    var commands =
        jdbc.queryForList(
            """
            select topic, message::text as message from checkout_command_outbox where saga_id = ?
            """,
            created);
    assertThat(commands).hasSize(1);
    assertThat(commands.getFirst().get("topic")).isEqualTo(CheckoutKafka.INVENTORY_COMMANDS);
    var command =
        tools.jackson.databind.json.JsonMapper.builder()
            .build()
            .readTree((String) commands.getFirst().get("message"));
    assertThat(command.path("sagaId").asString()).isEqualTo(created.toString());
    assertThat(command.path("orderId").asString()).isEqualTo(created.toString());
    assertThat(command.path("type").asString()).isEqualTo("ReserveStock");
    assertThat(new JsonContent(command.path("payload").toString()))
        .isStrictlyEqualTo("{\"lines\":[{\"productId\":\"" + product + "\",\"quantity\":2}]}");
  }

  @Test
  @DisplayName("Reembolso de pedido inexistente")
  void should_return_not_found_when_support_refunds_missing_order() {
    UUID missing = UUID.randomUUID();
    String path = "/api/orders/" + missing + "/refund";
    assertProblem(
        request("POST", path, token(null, "SUPPORT"), null),
        404,
        "order-not-found",
        "order not found: " + missing,
        path);
  }

  private MvcTestResult request(String method, String path, String bearer, String body) {
    return perform("GET".equals(method) ? get(path) : post(path), bearer, body);
  }

  private MvcTestResult perform(MockHttpServletRequestBuilder request, String bearer, String body) {
    if (bearer != null) {
      request.header("Authorization", "Bearer " + bearer);
    }
    if (body != null) {
      request.contentType(MediaType.APPLICATION_JSON).content(body);
    }
    return tester.perform(request);
  }

  private String token(UUID owner, String role) {
    return OrderBearer.issue(jdbc, issuer, owner, role);
  }

  private String lines(int quantity) {
    return "{\"lines\":[{\"productId\":\"" + product + "\",\"quantity\":" + quantity + "}]}";
  }

  private String orderJson(UUID id, String state, int quantity) {
    return """
    {"id":"%s","status":"%s","lines":[{"productId":"%s","quantity":%d}]}
    """
        .formatted(id, state, product, quantity);
  }

  private static void assertJson(MvcTestResult result, int status, String expected) {
    assertThat(result).hasStatus(status);
    assertThat(result).bodyJson().isStrictlyEqualTo(expected);
  }

  /**
   * Lab S17: order_lines no guarda la posición y el mapeo no fija un orden; Postgres puede devolver
   * las líneas por el índice (order_id, product_id). El contrato no garantiza el orden de las
   * líneas: se compara sin campos de más ni de menos, pero sin exigir el orden de los arrays.
   */
  private static void assertJsonIgnoringArrayOrder(
      MvcTestResult result, int status, String expected) {
    assertThat(result).hasStatus(status);
    assertThat(result)
        .bodyJson()
        .isEqualTo(expected, JsonAssert.comparator(JSONCompareMode.NON_EXTENSIBLE));
  }

  private static void assertProblem(
      MvcTestResult result, int status, String slug, String detail, String path) {
    String title = org.springframework.http.HttpStatus.valueOf(status).getReasonPhrase();
    assertJson(
        result,
        status,
        """
        {"type":"https://api.master-acdc.dev/problems/%s","title":"%s","status":%d,
         "detail":"%s","instance":"%s"}
        """
            .formatted(slug, title, status, detail, path));
  }

  private record OutboxRow(UUID orderId, String message, boolean hasOccurredAt) {}
}
