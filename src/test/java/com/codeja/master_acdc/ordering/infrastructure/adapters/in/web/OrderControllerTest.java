package com.codeja.master_acdc.ordering.infrastructure.adapters.in.web;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.BDDMockito.given;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.jwt;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.codeja.master_acdc.identity.infrastructure.config.HttpSecurityConfiguration;
import com.codeja.master_acdc.identity.infrastructure.config.JwtConfiguration;
import com.codeja.master_acdc.ordering.application.port.CancelOrderUseCase;
import com.codeja.master_acdc.ordering.application.port.CreateOrderUseCase;
import com.codeja.master_acdc.ordering.application.port.ListOrdersByStatusUseCase;
import com.codeja.master_acdc.ordering.application.port.OrderDetail;
import com.codeja.master_acdc.ordering.domain.exception.DuplicateProductException;
import com.codeja.master_acdc.ordering.domain.exception.EmptyOrderException;
import com.codeja.master_acdc.ordering.domain.exception.InsufficientStockException;
import com.codeja.master_acdc.ordering.domain.exception.OrderNotCancellableException;
import com.codeja.master_acdc.ordering.domain.exception.OrderNotFoundException;
import com.codeja.master_acdc.ordering.domain.exception.UnknownProductException;
import com.codeja.master_acdc.ordering.domain.model.OrderLine;
import com.codeja.master_acdc.ordering.domain.model.OrderStatus;
import com.codeja.master_acdc.ordering.domain.model.OrderSummary;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.webmvc.test.autoconfigure.WebMvcTest;
import org.springframework.context.annotation.Import;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;

@WebMvcTest({OrderCommandController.class, OrderQueryController.class})
@Import({HttpSecurityConfiguration.class, JwtConfiguration.class})
class OrderControllerTest {
  @Test
  void should_translate_pending_and_invalid_minimum_when_detail_service_rejects_query()
      throws Exception {
    UUID id = UUID.randomUUID();
    var scope = com.codeja.master_acdc.ordering.domain.model.OrderReadScope.None.INSTANCE;
    given(getOrderUseCase.get(id, scope, "3"))
        .willThrow(
            new com.codeja.master_acdc.ordering.application.OrderProjectionPendingException());
    mockMvc
        .perform(get("/api/orders/{id}", id).param("minVersion", "3").with(jwt()))
        .andExpect(status().isServiceUnavailable())
        .andExpect(header().string("Retry-After", "1"))
        .andExpect(jsonPath("$.type").value(TYPE_BASE + "order-projection-pending"));
    given(getOrderUseCase.get(id, scope, "0"))
        .willThrow(
            new com.codeja.master_acdc.ordering.application.InvalidOrderMinVersionException());
    mockMvc
        .perform(get("/api/orders/{id}", id).param("minVersion", "0").with(jwt()))
        .andExpect(status().isBadRequest())
        .andExpect(jsonPath("$.type").value(TYPE_BASE + "invalid-order-min-version"));
  }

  @org.springframework.test.context.bean.override.mockito.MockitoBean
  private com.codeja.master_acdc.identity.domain.port.SessionVersions versions;

  private static final String TYPE_BASE = "https://api.master-acdc.dev/problems/";
  private static final String CUSTOMER = "550e8400-e29b-41d4-a716-446655440000";
  private static final String A = "11111111-1111-1111-1111-111111111111";
  private static final String B = "22222222-2222-2222-2222-222222222222";

  @Autowired MockMvc mockMvc;

  @MockitoBean CancelOrderUseCase cancelOrderUseCase;
  @MockitoBean CreateOrderUseCase createOrderUseCase;
  @MockitoBean ListOrdersByStatusUseCase listOrdersByStatusUseCase;

  @MockitoBean
  com.codeja.master_acdc.ordering.application.port.GetOrderDetailUseCase getOrderUseCase;

  @Test
  void should_respond_201_when_request_valid() throws Exception {
    given(createOrderUseCase.create(any()))
        .willReturn(
            new OrderDetail(
                UUID.randomUUID(),
                OrderStatus.PENDING,
                List.of(new OrderLine(UUID.fromString(A), 3)),
                1));

    perform(CUSTOMER, lines(line(A, "3")))
        .andExpect(status().isCreated())
        .andExpect(header().string(HttpHeaders.ETAG, "\"1\""))
        .andExpect(header().doesNotExist(HttpHeaders.LOCATION))
        .andExpect(content().contentTypeCompatibleWith(MediaType.APPLICATION_JSON))
        .andExpect(jsonPath("$.id").isNotEmpty())
        .andExpect(jsonPath("$.customerId").doesNotExist())
        .andExpect(jsonPath("$.status").value("PENDING"))
        .andExpect(jsonPath("$.lines[0].productId").value(A))
        .andExpect(jsonPath("$.lines[0].quantity").value(3));
  }

  @Test
  void should_respond_forbidden_when_creation_account_has_no_customer() throws Exception {
    given(createOrderUseCase.create(any()))
        .willThrow(new org.springframework.security.access.AccessDeniedException("forbidden"));
    perform(null, lines(line(A, "3")))
        .andExpect(status().isForbidden())
        .andExpect(content().contentTypeCompatibleWith(MediaType.APPLICATION_PROBLEM_JSON))
        .andExpect(jsonPath("$.type").value(TYPE_BASE + "forbidden"));
  }

  @Test
  void should_ignore_legacy_header_when_delegating_creation() throws Exception {
    given(createOrderUseCase.create(any())).willThrow(new UnknownProductException());
    perform("no-es-uuid", lines(line(A, "3")))
        .andExpect(status().isUnprocessableEntity())
        .andExpect(content().contentTypeCompatibleWith(MediaType.APPLICATION_PROBLEM_JSON))
        .andExpect(jsonPath("$.type").value(TYPE_BASE + "unknown-product"));
  }

  @Test
  void should_respond_422_empty_order_when_no_lines() throws Exception {
    given(createOrderUseCase.create(any())).willThrow(new EmptyOrderException());

    perform(CUSTOMER, lines())
        .andExpect(status().isUnprocessableEntity())
        .andExpect(content().contentTypeCompatibleWith(MediaType.APPLICATION_PROBLEM_JSON))
        .andExpect(jsonPath("$.type").value(TYPE_BASE + "empty-order"));
  }

  @Test
  void should_respond_422_duplicate_product_when_product_repeated() throws Exception {
    given(createOrderUseCase.create(any()))
        .willThrow(new DuplicateProductException(UUID.fromString(A)));

    perform(CUSTOMER, lines(line(A, "2"), line(A, "3")))
        .andExpect(status().isUnprocessableEntity())
        .andExpect(content().contentTypeCompatibleWith(MediaType.APPLICATION_PROBLEM_JSON))
        .andExpect(jsonPath("$.type").value(TYPE_BASE + "duplicate-product"));
  }

  @Test
  void should_respond_422_invalid_quantity_when_quantity_not_positive() throws Exception {
    given(createOrderUseCase.create(any()))
        .willThrow(new com.codeja.master_acdc.ordering.domain.exception.InvalidQuantityException());
    perform(CUSTOMER, lines(line(A, "0"), line(B, "2")))
        .andExpect(status().isUnprocessableEntity())
        .andExpect(content().contentTypeCompatibleWith(MediaType.APPLICATION_PROBLEM_JSON))
        .andExpect(jsonPath("$.type").value(TYPE_BASE + "invalid-quantity"));
  }

  @Test
  void should_respond_422_unknown_product_when_inventory_lacks_record() throws Exception {
    given(createOrderUseCase.create(any())).willThrow(new UnknownProductException());

    perform(CUSTOMER, lines(line(A, "3")))
        .andExpect(status().isUnprocessableEntity())
        .andExpect(content().contentTypeCompatibleWith(MediaType.APPLICATION_PROBLEM_JSON))
        .andExpect(jsonPath("$.type").value(TYPE_BASE + "unknown-product"));
  }

  @Test
  void should_respond_409_insufficient_stock_when_stock_lacking() throws Exception {
    given(createOrderUseCase.create(any())).willThrow(new InsufficientStockException());

    perform(CUSTOMER, lines(line(A, "3")))
        .andExpect(status().isConflict())
        .andExpect(content().contentTypeCompatibleWith(MediaType.APPLICATION_PROBLEM_JSON))
        .andExpect(jsonPath("$.type").value(TYPE_BASE + "insufficient-stock"));
  }

  @Test
  void should_respond_forbidden_when_permission_precedes_body_and_stock_errors() throws Exception {
    given(createOrderUseCase.create(any()))
        .willThrow(new org.springframework.security.access.AccessDeniedException("forbidden"));

    perform(null, lines(line(A, "0"), line(B, "2")))
        .andExpect(status().isForbidden())
        .andExpect(content().contentTypeCompatibleWith(MediaType.APPLICATION_PROBLEM_JSON))
        .andExpect(jsonPath("$.type").value(TYPE_BASE + "forbidden"));
  }

  private ResultActions perform(String customerId, String body) throws Exception {
    MockHttpServletRequestBuilder request =
        post("/api/orders")
            .with(
                jwt()
                    .authorities(
                        new org.springframework.security.core.authority.SimpleGrantedAuthority(
                            "order:create")))
            .contentType(MediaType.APPLICATION_JSON)
            .content(body);
    if (customerId != null) {
      request.header("X-Customer-Id", customerId);
    }
    return mockMvc.perform(request);
  }

  private static String line(String productId, String quantity) {
    return "{\"productId\":\"" + productId + "\",\"quantity\":" + quantity + "}";
  }

  private static String lines(String... lines) {
    return "{\"lines\":[" + String.join(",", lines) + "]}";
  }

  @Test
  void should_respond_forbidden_when_cancellation_permission_is_missing() throws Exception {
    given(cancelOrderUseCase.cancel(any()))
        .willThrow(new org.springframework.security.access.AccessDeniedException("forbidden"));
    mockMvc
        .perform(
            post("/api/orders/{id}/cancellation", "550e8400-e29b-41d4-a716-446655440000")
                .with(jwt()))
        .andExpect(status().isForbidden())
        .andExpect(jsonPath("$.type").value(TYPE_BASE + "forbidden"));
  }

  @Test
  void should_respond_not_found_when_cancellation_account_has_no_customer() throws Exception {
    given(cancelOrderUseCase.cancel(any())).willThrow(new OrderNotFoundException(null));
    mockMvc
        .perform(
            post("/api/orders/{id}/cancellation", "550e8400-e29b-41d4-a716-446655440000")
                .with(jwt())
                .header("X-Customer-Id", "no-es-uuid"))
        .andExpect(status().isNotFound())
        .andExpect(jsonPath("$.type").value(TYPE_BASE + "order-not-found"));
  }

  @Test
  void should_respond_404_order_not_found_when_order_id_not_uuid() throws Exception {
    given(cancelOrderUseCase.cancel(any())).willThrow(new OrderNotFoundException(null));
    mockMvc
        .perform(
            post("/api/orders/{id}/cancellation", "no-uuid")
                .with(jwt())
                .header("X-Customer-Id", CUSTOMER))
        .andExpect(status().isNotFound())
        .andExpect(jsonPath("$.type").value(TYPE_BASE + "order-not-found"));
  }

  @Test
  void should_respond_404_order_not_found_when_use_case_throws() throws Exception {
    given(cancelOrderUseCase.cancel(any())).willThrow(new OrderNotFoundException(null));

    mockMvc
        .perform(
            post("/api/orders/{id}/cancellation", "550e8400-e29b-41d4-a716-446655440000")
                .with(jwt())
                .header("X-Customer-Id", CUSTOMER))
        .andExpect(status().isNotFound())
        .andExpect(jsonPath("$.type").value(TYPE_BASE + "order-not-found"));
  }

  @Test
  void should_respond_409_order_not_cancellable_when_use_case_throws() throws Exception {
    given(cancelOrderUseCase.cancel(any())).willThrow(new OrderNotCancellableException(null));

    mockMvc
        .perform(
            post("/api/orders/{id}/cancellation", "550e8400-e29b-41d4-a716-446655440000")
                .with(jwt())
                .header("X-Customer-Id", CUSTOMER))
        .andExpect(status().isConflict())
        .andExpect(jsonPath("$.type").value(TYPE_BASE + "order-not-cancellable"));
  }

  @Test
  void should_respond_200_cancelled_when_use_case_returns() throws Exception {
    given(cancelOrderUseCase.cancel(any()))
        .willReturn(
            new OrderDetail(
                UUID.fromString("550e8400-e29b-41d4-a716-446655440000"),
                OrderStatus.CANCELLED,
                List.of(new OrderLine(UUID.fromString(A), 3)),
                2));

    mockMvc
        .perform(
            post("/api/orders/{id}/cancellation", "550e8400-e29b-41d4-a716-446655440000")
                .with(jwt())
                .header("X-Customer-Id", CUSTOMER))
        .andExpect(status().isOk())
        .andExpect(header().string(HttpHeaders.ETAG, "\"2\""))
        .andExpect(jsonPath("$.status").value("CANCELLED"));
  }

  @Test
  @DisplayName("Listado sin sort usa el orden predeterminado")
  void should_use_default_sort_when_sort_is_absent() throws Exception {
    mockMvc
        .perform(
            get("/api/orders")
                .with(
                    jwt()
                        .authorities(
                            new org.springframework.security.core.authority.SimpleGrantedAuthority(
                                "order:read-own")))
                .param("status", "PAID"))
        .andExpect(status().isOk());
    org.mockito.Mockito.verify(listOrdersByStatusUseCase)
        .list(
            new com.codeja.master_acdc.ordering.domain.model.OrderListingCriteria(
                OrderStatus.PAID,
                com.codeja.master_acdc.ordering.domain.model.OrderReadScope.None.INSTANCE,
                "id ASC"));
  }

  @Test
  @DisplayName("Pedidos PAID listados con nombre y métricas")
  void should_return_paid_summaries_when_status_is_paid() throws Exception {
    given(
            listOrdersByStatusUseCase.list(
                new com.codeja.master_acdc.ordering.domain.model.OrderListingCriteria(
                    OrderStatus.PAID,
                    com.codeja.master_acdc.ordering.domain.model.OrderReadScope.None.INSTANCE,
                    "id ASC")))
        .willReturn(List.of(new OrderSummary(UUID.randomUUID(), "Ada", 2, 5)));

    mockMvc
        .perform(
            get("/api/orders")
                .with(
                    jwt()
                        .authorities(
                            new org.springframework.security.core.authority.SimpleGrantedAuthority(
                                "order:read-own")))
                .param("status", "PAID"))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$[0].customerName").value("Ada"))
        .andExpect(jsonPath("$[0].lineCount").value(2))
        .andExpect(jsonPath("$[0].totalUnits").value(5));
  }

  @Test
  @DisplayName("Status en minúsculas")
  void should_reject_lowercase_status_when_status_name_is_not_exact() throws Exception {
    mockMvc
        .perform(
            get("/api/orders")
                .with(
                    jwt()
                        .authorities(
                            new org.springframework.security.core.authority.SimpleGrantedAuthority(
                                "order:read-own")))
                .param("status", "paid"))
        .andExpect(status().isBadRequest())
        .andExpect(jsonPath("$.type").value(TYPE_BASE + "invalid-order-status"));
  }

  @Test
  @DisplayName("Sin parámetro status")
  void should_reject_missing_status_when_status_parameter_is_absent() throws Exception {
    mockMvc
        .perform(
            get("/api/orders")
                .with(
                    jwt()
                        .authorities(
                            new org.springframework.security.core.authority.SimpleGrantedAuthority(
                                "order:read-own"))))
        .andExpect(status().isBadRequest())
        .andExpect(jsonPath("$.type").value(TYPE_BASE + "missing-order-status"));
  }
}
