package com.codeja.master_acdc.ordering.infrastructure.adapters.in.web;

import static org.mockito.BDDMockito.given;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.jwt;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.codeja.master_acdc.identity.infrastructure.config.HttpSecurityConfiguration;
import com.codeja.master_acdc.identity.infrastructure.config.JwtConfiguration;
import com.codeja.master_acdc.ordering.application.OrderProjectionPendingException;
import com.codeja.master_acdc.ordering.application.port.GetOrderSupportUseCase;
import com.codeja.master_acdc.ordering.application.port.OrderSupportDetail;
import com.codeja.master_acdc.ordering.domain.exception.OrderNotFoundException;
import com.codeja.master_acdc.ordering.domain.model.OrderStatus;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.webmvc.test.autoconfigure.WebMvcTest;
import org.springframework.context.annotation.Import;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;

@WebMvcTest(OrderSupportController.class)
@Import({HttpSecurityConfiguration.class, JwtConfiguration.class})
class OrderSupportControllerTest {
  private final UUID order = UUID.randomUUID();
  @Autowired private MockMvc mvc;
  @MockitoBean private GetOrderSupportUseCase support;
  @MockitoBean private com.codeja.master_acdc.identity.domain.port.SessionVersions versions;

  @Test
  void should_return_projected_history_when_support_reads_a_complete_view() throws Exception {
    given(support.get(order))
        .willReturn(
            new OrderSupportDetail(
                order, OrderStatus.PENDING, true, List.of(entry()), Optional.empty()));

    mvc.perform(
            get("/api/orders/{id}/support", order)
                .with(jwt().authorities(new SimpleGrantedAuthority("order:read-any"))))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.id").value(order.toString()))
        .andExpect(jsonPath("$.history[0].step").doesNotExist())
        .andExpect(jsonPath("$.saga").doesNotExist());
  }

  @Test
  void should_translate_missing_and_incomplete_when_view_is_not_ready() throws Exception {
    org.mockito.BDDMockito.willThrow(new OrderNotFoundException(order)).given(support).get(order);
    mvc.perform(
            get("/api/orders/{id}/support", order)
                .with(jwt().authorities(new SimpleGrantedAuthority("order:read-any"))))
        .andExpect(status().isNotFound())
        .andExpect(
            jsonPath("$.type").value("https://api.master-acdc.dev/problems/order-not-found"));

    org.mockito.BDDMockito.willThrow(new OrderProjectionPendingException())
        .given(support)
        .get(order);
    mvc.perform(
            get("/api/orders/{id}/support", order)
                .with(jwt().authorities(new SimpleGrantedAuthority("order:read-any"))))
        .andExpect(status().isServiceUnavailable())
        .andExpect(header().string("Retry-After", "1"))
        .andExpect(
            jsonPath("$.type")
                .value("https://api.master-acdc.dev/problems/order-projection-pending"));
  }

  private static OrderSupportDetail.Entry entry() {
    return new OrderSupportDetail.Entry(
        UUID.randomUUID(),
        "OrderCheckoutProgressed",
        Instant.parse("2026-12-07T10:15:30Z"),
        1,
        1,
        0,
        true,
        0,
        Optional.of(
            new OrderSupportDetail.Checkout(
                UUID.randomUUID(),
                1,
                0,
                "CHECKOUT_STARTED",
                "RESERVING_STOCK",
                0,
                Optional.empty(),
                Optional.empty(),
                Optional.empty())),
        Optional.empty(),
        null);
  }
}
