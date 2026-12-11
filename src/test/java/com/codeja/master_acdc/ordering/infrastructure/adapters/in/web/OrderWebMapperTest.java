package com.codeja.master_acdc.ordering.infrastructure.adapters.in.web;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.codeja.master_acdc.ordering.application.port.OrderDetail;
import com.codeja.master_acdc.ordering.application.port.OrderDetailWithNames;
import com.codeja.master_acdc.ordering.domain.exception.InvalidOrderSortException;
import com.codeja.master_acdc.ordering.domain.model.OrderLine;
import com.codeja.master_acdc.ordering.domain.model.OrderStatus;
import com.codeja.master_acdc.ordering.domain.model.OrderSummary;
import com.codeja.master_acdc.ordering.domain.model.RequestedOrderLine;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

class OrderWebMapperTest {
  @Test
  @DisplayName("Detalle incluye nombre y disponibilidad")
  void should_map_product_names_when_mapping_order_detail() {
    UUID id = UUID.randomUUID();
    UUID product = UUID.randomUUID();
    assertThat(
            OrderWebMapper.detail(
                new OrderDetailWithNames(
                    id,
                    OrderStatus.PENDING,
                    List.of(new OrderDetailWithNames.Line(product, 2, "Actual")),
                    new OrderDetailWithNames.Metadata(1, true, java.util.Optional.empty()))))
        .isEqualTo(
            new OrderDetailResponse(
                id,
                OrderStatus.PENDING,
                List.of(new OrderDetailResponse.DetailLine(product, 2, "Actual")),
                true,
                null));
  }

  @Test
  @DisplayName("Detalle incluye el motivo del rechazo cuando está registrado")
  void should_map_rejection_reason_when_detail_is_rejected() {
    UUID id = UUID.randomUUID();
    var detail =
        new OrderDetailWithNames(
            id,
            OrderStatus.REJECTED,
            List.of(new OrderDetailWithNames.Line(UUID.randomUUID(), 1, "Producto")),
            new OrderDetailWithNames.Metadata(
                2, true, java.util.Optional.of("INSUFFICIENT_STOCK")));
    assertThat(OrderWebMapper.detail(detail).rejectionReason()).isEqualTo("INSUFFICIENT_STOCK");
    assertThat(OrderWebMapper.detail(detail).status()).isEqualTo(OrderStatus.REJECTED);
  }

  @Test
  void should_report_invalid_sort_when_mapping_listing_criteria() {
    assertThatThrownBy(() -> OrderWebMapper.listingCriteria("PAID", "id DOWN"))
        .isInstanceOf(InvalidOrderSortException.class);
    var problem =
        new OrderExceptionHandler().handleInvalidOrderSort(new InvalidOrderSortException());
    assertThat(problem.getStatus()).isEqualTo(400);
    assertThat(problem.getType())
        .hasToString("https://api.master-acdc.dev/problems/invalid-order-sort");
  }

  @Test
  @DisplayName("Listado ordenado por unidades descendentes")
  void should_preserve_sort_when_mapping_listing_criteria() {
    assertThat(OrderWebMapper.listingCriteria("PAID", "totalUnits DESC").sort())
        .isEqualTo("totalUnits DESC");
  }

  @Test
  void should_require_exact_status_when_mapping_listing_criteria() {
    assertThat(OrderWebMapper.listingCriteria("PAID", "id ASC"))
        .isEqualTo(
            new com.codeja.master_acdc.ordering.domain.model.OrderListingCriteria(
                OrderStatus.PAID,
                com.codeja.master_acdc.ordering.domain.model.OrderReadScope.None.INSTANCE,
                "id ASC"));
    for (String value : new String[] {null, "", " "}) {
      assertThatThrownBy(() -> OrderWebMapper.listingCriteria(value, "id ASC"))
          .isInstanceOf(
              com.codeja.master_acdc.ordering.domain.exception.MissingOrderStatusException.class);
    }
    for (String value : new String[] {"paid", "OTHER"}) {
      assertThatThrownBy(() -> OrderWebMapper.listingCriteria(value, "id ASC"))
          .isInstanceOf(
              com.codeja.master_acdc.ordering.domain.exception.InvalidOrderStatusException.class);
    }
  }

  @Test
  void should_preserve_raw_lines_when_mapping_request_before_authorization() {
    UUID product = UUID.randomUUID();
    assertThat(
            OrderWebMapper.toLines(
                new CreateOrderRequest(List.of(new CreateOrderRequest.Line(product, 0)))))
        .containsExactly(new RequestedOrderLine(product, 0));
    assertThat(OrderWebMapper.toLines(null)).isEmpty();
    assertThat(OrderWebMapper.toLines(new CreateOrderRequest(null))).isEmpty();
    assertThat(OrderWebMapper.orderId("bad-id")).isNull();
    assertThat(OrderWebMapper.orderId(product.toString())).isEqualTo(product);
  }

  @Test
  void should_map_public_fields_when_mapping_order_and_summary() {
    var order =
        new OrderDetail(
            UUID.randomUUID(),
            OrderStatus.PAID,
            List.of(new OrderLine(UUID.randomUUID(), 3)),
            3,
            true);
    assertThat(OrderWebMapper.response(order))
        .isEqualTo(
            new OrderResponse(
                order.id(),
                OrderStatus.PAID,
                List.of(new OrderResponse.Line(order.lines().getFirst().productId(), 3)),
                true));
    assertThat(OrderWebMapper.summary(new OrderSummary(order.id(), null, 1, 3)))
        .isEqualTo(new OrderSummaryResponse(order.id(), null, 1, 3));
  }
}
