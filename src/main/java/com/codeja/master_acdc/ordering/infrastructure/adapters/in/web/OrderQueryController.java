package com.codeja.master_acdc.ordering.infrastructure.adapters.in.web;

import com.codeja.master_acdc.ordering.application.port.GetOrderDetailUseCase;
import com.codeja.master_acdc.ordering.application.port.ListOrdersByStatusUseCase;
import com.codeja.master_acdc.ordering.domain.model.OrderReadScope;
import io.swagger.v3.oas.annotations.Parameter;
import io.swagger.v3.oas.annotations.headers.Header;
import io.swagger.v3.oas.annotations.media.Content;
import io.swagger.v3.oas.annotations.media.Schema;
import io.swagger.v3.oas.annotations.responses.ApiResponse;
import java.util.List;
import org.springframework.http.ProblemDetail;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

@RestController
class OrderQueryController {
  private final ListOrdersByStatusUseCase listOrders;
  private final GetOrderDetailUseCase getOrder;

  OrderQueryController(ListOrdersByStatusUseCase listOrders, GetOrderDetailUseCase getOrder) {
    this.listOrders = listOrders;
    this.getOrder = getOrder;
  }

  @GetMapping(value = "/api/orders", produces = "application/json")
  @org.springframework.security.access.prepost.PreAuthorize(
      "hasAnyAuthority('order:read-own','order:read-any')")
  public List<OrderSummaryResponse> list(
      @RequestParam(value = "status", required = false) String status,
      @RequestParam(value = "sort", required = false) String sort) {
    return listOrders
        .list(OrderWebMapper.listingCriteria(status, sort == null ? "id ASC" : sort))
        .stream()
        .map(OrderWebMapper::summary)
        .toList();
  }

  @GetMapping(value = "/api/orders/{id}", produces = "application/json")
  @ApiResponse(responseCode = "200", description = "Snapshot completo, eventualmente consistente")
  @ApiResponse(
      responseCode = "400",
      description = "minVersion no es un entero positivo soportado",
      content =
          @Content(
              mediaType = "application/problem+json",
              schema = @Schema(implementation = ProblemDetail.class)))
  @ApiResponse(
      responseCode = "503",
      description = "La proyección aún no alcanza minVersion",
      headers = @Header(name = "Retry-After", schema = @Schema(type = "string", example = "1")),
      content =
          @Content(
              mediaType = "application/problem+json",
              schema = @Schema(implementation = ProblemDetail.class)))
  public OrderDetailResponse detail(
      @PathVariable("id") String id,
      @Parameter(
              description = "Versión mínima obtenida del ETag del comando",
              schema = @Schema(type = "integer", minimum = "1", maximum = "2147483647"))
          @RequestParam(value = "minVersion", required = false)
          String minVersion) {
    return OrderWebMapper.detail(
        getOrder.get(OrderWebMapper.orderId(id), OrderReadScope.None.INSTANCE, minVersion));
  }
}
