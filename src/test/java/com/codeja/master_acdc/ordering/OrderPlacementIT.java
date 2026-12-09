package com.codeja.master_acdc.ordering;

import static com.github.tomakehurst.wiremock.client.WireMock.getRequestedFor;
import static com.github.tomakehurst.wiremock.client.WireMock.okJson;
import static com.github.tomakehurst.wiremock.client.WireMock.urlPathEqualTo;
import static java.util.concurrent.TimeUnit.SECONDS;
import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.codeja.master_acdc.OrderBearer;
import com.codeja.master_acdc.identity.domain.port.AccessTokenIssuer;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import tools.jackson.databind.json.JsonMapper;

class OrderPlacementIT extends CheckoutSupport {

  private static final String TYPE_BASE = "https://api.master-acdc.dev/problems/";
  private static final UUID CUSTOMER = UUID.fromString("550e8400-e29b-41d4-a716-446655440000");
  private static final UUID A = UUID.fromString("11111111-1111-1111-1111-111111111111");
  private static final UUID B = UUID.fromString("22222222-2222-2222-2222-222222222222");
  private static final UUID X = UUID.fromString("99999999-9999-9999-9999-999999999999");
  private static final JsonMapper JSON = JsonMapper.builder().build();

  @Autowired MockMvc mockMvc;
  @Autowired AccessTokenIssuer tokenIssuer;
  private String bearer;

  @BeforeEach
  void prepare() {
    bearer = OrderBearer.issue(jdbc, tokenIssuer, CUSTOMER, "CUSTOMER");
    registerPrices();
  }

  @Test
  void should_return_problem_without_changes_when_body_is_missing_or_malformed() throws Exception {
    stock(A, 10);
    for (String body : List.of("", "{")) {
      place(body)
          .andExpect(status().isBadRequest())
          .andExpect(content().contentTypeCompatibleWith(MediaType.APPLICATION_PROBLEM_JSON))
          .andExpect(jsonPath("$.title").value("Invalid request"))
          .andExpect(jsonPath("$.detail").value("request body is missing or malformed"));
      assertThat(orderCount()).isZero();
      assertThat(available(A)).isEqualTo(10);
    }
    assertNoPriceLookup();
  }

  @Test
  @DisplayName("Pedido creado con stock disponible")
  void should_accept_order_and_capture_payment_when_lines_have_stock() throws Exception {
    stock(A, 10);
    stock(B, 5);
    UUID id = accepted(lines(line(A, "3"), line(B, "2")));

    assertThat(orderStatus(id)).isEqualTo("PENDING");
    assertThat(lineCount()).isEqualTo(2);
    assertThat(quantityOf(A)).isEqualTo(3);
    assertThat(available(A)).isEqualTo(10);
    assertThat(available(B)).isEqualTo(5);

    settleCheckout();
    assertThat(sagaState(id)).isEqualTo("CAPTURING_PAYMENT");
    assertThat(available(A)).isEqualTo(7);
    assertThat(available(B)).isEqualTo(3);

    capture(id);
    assertThat(orderStatus(id)).isEqualTo("PAID");
    assertThat(available(A)).isEqualTo(7);
    assertThat(available(B)).isEqualTo(3);
  }

  @Test
  @DisplayName("Frontera: cantidad igual al stock disponible")
  void should_accept_order_and_leave_zero_stock_when_quantity_equals_stock() throws Exception {
    stock(A, 10);
    UUID id = accepted(lines(line(A, "10")));

    settleCheckout();
    assertThat(available(A)).isZero();
    capture(id);
    assertThat(orderStatus(id)).isEqualTo("PAID");
    assertThat(available(A)).isZero();
  }

  @Test
  @DisplayName("Frontera: cantidad una unidad por encima del stock")
  void should_reject_order_and_keep_stock_when_quantity_exceeds_by_one() throws Exception {
    stock(A, 10);
    UUID id = accepted(lines(line(A, "11")));

    settleCheckout();
    assertThat(sagaState(id)).isEqualTo("FAILED");
    assertThat(orderStatus(id)).isEqualTo("REJECTED");
    assertThat(available(A)).isEqualTo(10);
    assertThat(commands(CheckoutKafka.PAYMENTS_COMMANDS, id)).isZero();
  }

  @Test
  @DisplayName("Cuenta sin cliente no crea pedido")
  void should_reject_creation_when_account_has_no_customer() throws Exception {
    stock(A, 10);
    String anonymousCustomer = OrderBearer.issue(jdbc, tokenIssuer, null, "CUSTOMER");
    mockMvc
        .perform(request(anonymousCustomer, null, lines(line(A, "3"))))
        .andExpect(status().isForbidden())
        .andExpect(jsonPath("$.type").value(TYPE_BASE + "forbidden"));

    assertThat(orderCount()).isZero();
    assertThat(available(A)).isEqualTo(10);
    assertNoPriceLookup();
  }

  @Test
  @DisplayName("Cabecera antigua no suplanta identidad")
  void should_ignore_legacy_header_when_account_has_customer() throws Exception {
    stock(A, 10);
    UUID id = acceptedWithHeader(lines(line(A, "3")), "no-es-uuid");

    settleCheckout();
    assertThat(available(A)).isEqualTo(7);
    assertThat(jdbc.queryForObject("select customer_id from orders where id = ?", UUID.class, id))
        .isEqualTo(CUSTOMER);
  }

  @Test
  @DisplayName("Pedido sin líneas")
  void should_reject_422_empty_order_when_no_lines() throws Exception {
    stock(A, 10);
    place(lines())
        .andExpect(status().isUnprocessableEntity())
        .andExpect(jsonPath("$.type").value(TYPE_BASE + "empty-order"));

    assertThat(orderCount()).isZero();
    assertThat(available(A)).isEqualTo(10);
    assertNoPriceLookup();
  }

  @Test
  @DisplayName("Producto repetido en dos líneas")
  void should_reject_422_duplicate_product_when_product_repeated() throws Exception {
    stock(A, 10);
    place(lines(line(A, "2"), line(A, "3")))
        .andExpect(status().isUnprocessableEntity())
        .andExpect(jsonPath("$.type").value(TYPE_BASE + "duplicate-product"));

    assertThat(orderCount()).isZero();
    assertThat(available(A)).isEqualTo(10);
    assertNoPriceLookup();
  }

  @Test
  @DisplayName("Cantidad cero o negativa")
  void should_reject_422_invalid_quantity_when_quantity_not_positive() throws Exception {
    stock(A, 10);
    stock(B, 5);
    place(lines(line(A, "0"), line(B, "2")))
        .andExpect(status().isUnprocessableEntity())
        .andExpect(jsonPath("$.type").value(TYPE_BASE + "invalid-quantity"));

    assertThat(orderCount()).isZero();
    assertThat(available(A)).isEqualTo(10);
    assertThat(available(B)).isEqualTo(5);
    assertNoPriceLookup();
  }

  @Test
  @DisplayName("Línea sin producto")
  void should_reject_422_invalid_line_when_product_missing() throws Exception {
    stock(A, 10);
    place("{\"lines\":[{\"quantity\":2}," + line(A, "1") + "]}")
        .andExpect(status().isUnprocessableEntity())
        .andExpect(jsonPath("$.type").value(TYPE_BASE + "invalid-line"));

    assertThat(orderCount()).isZero();
    assertThat(available(A)).isEqualTo(10);
    assertNoPriceLookup();
  }

  @Test
  @DisplayName("Pedido con producto desconocido")
  void should_accept_order_and_reject_unknown_product_when_inventory_lacks_it() throws Exception {
    stock(A, 10);
    UUID id = accepted(lines(line(A, "3"), line(X, "1")));

    settleCheckout();
    assertThat(sagaState(id)).isEqualTo("FAILED");
    assertThat(sagaReason(id)).isEqualTo("UNKNOWN_PRODUCT");
    assertThat(orderStatus(id)).isEqualTo("REJECTED");
    assertThat(available(A)).isEqualTo(10);
    assertThat(commands(CheckoutKafka.PAYMENTS_COMMANDS, id)).isZero();
  }

  @Test
  @DisplayName("Una línea sin stock suficiente")
  void should_reject_order_and_keep_all_stock_when_one_line_lacks_stock() throws Exception {
    stock(A, 10);
    stock(B, 1);
    UUID id = accepted(lines(line(A, "3"), line(B, "2")));

    settleCheckout();
    assertThat(sagaState(id)).isEqualTo("FAILED");
    assertThat(sagaReason(id)).isEqualTo("INSUFFICIENT_STOCK");
    assertThat(orderStatus(id)).isEqualTo("REJECTED");
    assertThat(available(A)).isEqualTo(10);
    assertThat(available(B)).isEqualTo(1);
    assertThat(commands(CheckoutKafka.PAYMENTS_COMMANDS, id)).isZero();
  }

  @Test
  @DisplayName("Precedencia: error de cabecera antes que cuerpo y stock")
  void should_reject_permission_before_body_when_actor_cannot_create_orders() throws Exception {
    stock(A, 10);
    stock(B, 1);
    String manager = OrderBearer.issue(jdbc, tokenIssuer, CUSTOMER, "CATALOG_MANAGER");
    mockMvc
        .perform(request(manager, null, lines(line(A, "0"), line(B, "2"))))
        .andExpect(status().isForbidden())
        .andExpect(jsonPath("$.type").value(TYPE_BASE + "forbidden"));

    assertThat(orderCount()).isZero();
    assertThat(available(A)).isEqualTo(10);
    assertThat(available(B)).isEqualTo(1);
    assertNoPriceLookup();
  }

  @Test
  @DisplayName("Precedencia: error de cuerpo antes que stock")
  void should_reject_422_body_precedence_when_body_and_stock_errors() throws Exception {
    stock(A, 10);
    stock(B, 1);
    place(lines(line(A, "0"), line(B, "2")))
        .andExpect(status().isUnprocessableEntity())
        .andExpect(jsonPath("$.type").value(TYPE_BASE + "invalid-quantity"));

    assertThat(orderCount()).isZero();
    assertThat(available(A)).isEqualTo(10);
    assertThat(available(B)).isEqualTo(1);
    assertNoPriceLookup();
  }

  @Test
  @DisplayName("Precedencia: producto desconocido antes que stock insuficiente")
  void should_reject_unknown_product_when_other_line_lacks_stock() throws Exception {
    stock(B, 1);
    UUID id = accepted(lines(line(B, "2"), line(X, "1")));

    settleCheckout();
    assertThat(sagaState(id)).isEqualTo("FAILED");
    assertThat(sagaReason(id)).isEqualTo("UNKNOWN_PRODUCT");
    assertThat(orderStatus(id)).isEqualTo("REJECTED");
    assertThat(available(B)).isEqualTo(1);
  }

  @Test
  @DisplayName("Dos pedidos concurrentes por la última unidad")
  void should_accept_two_orders_and_capture_only_one_when_contending_last_unit() throws Exception {
    stock(A, 1);
    ExecutorService executor = Executors.newFixedThreadPool(2);
    CountDownLatch start = new CountDownLatch(1);
    Callable<UUID> attempt =
        () -> {
          start.await();
          return accepted(lines(line(A, "1")));
        };

    try {
      Future<UUID> first = executor.submit(attempt);
      Future<UUID> second = executor.submit(attempt);
      start.countDown();
      List<UUID> ids = List.of(first.get(30, SECONDS), second.get(30, SECONDS));
      assertThat(ids).doesNotHaveDuplicates();

      settleCheckout();
      UUID winner =
          jdbc.queryForObject(
              "select id from checkout_saga where state = 'CAPTURING_PAYMENT'", UUID.class);
      UUID loser = ids.stream().filter(id -> !id.equals(winner)).findFirst().orElseThrow();
      assertThat(sagaState(loser)).isEqualTo("FAILED");
      assertThat(orderStatus(loser)).isEqualTo("REJECTED");
      assertThat(available(A)).isZero();
      assertThat(commands(CheckoutKafka.PAYMENTS_COMMANDS, loser)).isZero();

      capture(winner);
      assertThat(orderStatus(winner)).isEqualTo("PAID");
      assertThat(orderStatus(loser)).isEqualTo("REJECTED");
      assertThat(commands(CheckoutKafka.PAYMENTS_COMMANDS, winner)).isEqualTo(1);
      assertThat(available(A)).isZero();
    } finally {
      executor.shutdownNow();
    }
  }

  private UUID accepted(String body) throws Exception {
    var response =
        place(body)
            .andExpect(status().isAccepted())
            .andExpect(header().string("ETag", "\"1\""))
            .andExpect(jsonPath("$.customerId").doesNotExist())
            .andReturn()
            .getResponse();
    UUID id = UUID.fromString(JSON.readTree(response.getContentAsString()).path("id").asText());
    assertThat(response.getHeader("Location")).isEqualTo("/api/orders/" + id);
    return id;
  }

  private UUID acceptedWithHeader(String body, String customerHeader) throws Exception {
    var response =
        mockMvc
            .perform(request(bearer, customerHeader, body))
            .andExpect(status().isAccepted())
            .andReturn()
            .getResponse();
    return UUID.fromString(JSON.readTree(response.getContentAsString()).path("id").asText());
  }

  private void capture(UUID sagaId) {
    assertThat(sagaState(sagaId)).isEqualTo("CAPTURING_PAYMENT");
    sendReply(CheckoutKafka.paymentCaptured(sagaId), sagaId);
    settleCheckout();
    assertThat(sagaState(sagaId)).isEqualTo("COMPLETED");
  }

  private ResultActions place(String body) throws Exception {
    return mockMvc.perform(request(bearer, CUSTOMER.toString(), body));
  }

  private MockHttpServletRequestBuilder request(
      String authorization, String customerHeader, String body) {
    MockHttpServletRequestBuilder request =
        post("/api/orders")
            .header("Authorization", "Bearer " + authorization)
            .contentType(MediaType.APPLICATION_JSON)
            .content(body);
    if (customerHeader != null) {
      request.header("X-Customer-Id", customerHeader);
    }
    return request;
  }

  private void registerPrices() {
    wiremock()
        .register(
            com.github.tomakehurst.wiremock.client.WireMock.get(
                    urlPathEqualTo("/internal/catalog/prices"))
                .atPriority(1)
                .willReturn(
                    okJson(
                        """
                        [{"id":"%s","sku":"A","amount":100},
                         {"id":"%s","sku":"B","amount":100},
                         {"id":"%s","sku":"X","amount":100}]
                        """
                            .formatted(A, B, X))));
  }

  private void assertNoPriceLookup() {
    wiremock().verifyThat(0, getRequestedFor(urlPathEqualTo("/internal/catalog/prices")));
  }

  private static String line(UUID productId, String quantity) {
    return "{\"productId\":\"" + productId + "\",\"quantity\":" + quantity + "}";
  }

  private static String lines(String... lines) {
    return "{\"lines\":[" + String.join(",", lines) + "]}";
  }

  private int orderCount() {
    return jdbc.queryForObject("select count(*) from orders", Integer.class);
  }

  private int lineCount() {
    return jdbc.queryForObject("select count(*) from order_lines", Integer.class);
  }

  private int quantityOf(UUID productId) {
    return jdbc.queryForObject(
        "select quantity from order_lines where product_id = ?", Integer.class, productId);
  }
}
