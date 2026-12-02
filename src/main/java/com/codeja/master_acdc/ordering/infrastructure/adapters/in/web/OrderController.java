package com.codeja.master_acdc.ordering.infrastructure.adapters.in.web;

import com.codeja.master_acdc.ordering.application.port.CancelOrderCommand;
import com.codeja.master_acdc.ordering.application.port.CancelOrderUseCase;
import com.codeja.master_acdc.ordering.application.port.CreateOrderUseCase;
import com.codeja.master_acdc.ordering.application.port.GetOrderDetailUseCase;
import com.codeja.master_acdc.ordering.application.port.ListOrdersByStatusUseCase;
import com.codeja.master_acdc.ordering.application.port.OrderDetail;
import com.codeja.master_acdc.ordering.application.port.PlaceOrderCommand;
import io.swagger.v3.oas.annotations.headers.Header;
import io.swagger.v3.oas.annotations.media.Schema;
import io.swagger.v3.oas.annotations.responses.ApiResponse;
import java.util.List;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

@RestController
class OrderController {

  private final CreateOrderUseCase createOrderUseCase;
  private final CancelOrderUseCase cancelOrderUseCase;
  private final ListOrdersByStatusUseCase listOrdersByStatusUseCase;
  private final GetOrderDetailUseCase getOrderUseCase;

  public OrderController(
      CreateOrderUseCase createOrderUseCase,
      CancelOrderUseCase cancelOrderUseCase,
      ListOrdersByStatusUseCase listOrdersByStatusUseCase,
      GetOrderDetailUseCase getOrderUseCase) {
    this.createOrderUseCase = createOrderUseCase;
    this.cancelOrderUseCase = cancelOrderUseCase;
    this.listOrdersByStatusUseCase = listOrdersByStatusUseCase;
    this.getOrderUseCase = getOrderUseCase;
  }

  @GetMapping(value = "/api/orders", produces = "application/json")
  @org.springframework.security.access.prepost.PreAuthorize(
      "hasAnyAuthority('order:read-own','order:read-any')")
  public List<OrderSummaryResponse> list(
      @RequestParam(value = "status", required = false) String status,
      @RequestParam(value = "sort", required = false) String sort) {
    return listOrdersByStatusUseCase
        .list(OrderWebMapper.listingCriteria(status, sort == null ? "id ASC" : sort))
        .stream()
        .map(OrderWebMapper::summary)
        .toList();
  }

  @GetMapping(value = "/api/orders/{id}", produces = "application/json")
  public OrderDetailResponse detail(@PathVariable("id") String id) {
    return OrderWebMapper.detail(getOrderUseCase.get(OrderWebMapper.orderId(id)));
  }

  @PostMapping(value = "/api/orders", produces = "application/json")
  @ApiResponse(
      responseCode = "201",
      description = "Pedido creado",
      headers =
          @Header(
              name = "ETag",
              description = "Versión final del pedido entre comillas",
              schema = @Schema(type = "string", example = "\"1\"")))
  public ResponseEntity<OrderResponse> create(@RequestBody CreateOrderRequest request) {
    OrderDetail order =
        createOrderUseCase.create(new PlaceOrderCommand(null, OrderWebMapper.toLines(request)));
    return ResponseEntity.status(HttpStatus.CREATED)
        .eTag("\"" + order.version() + "\"")
        .body(OrderWebMapper.response(order));
  }

  @PostMapping(value = "/api/orders/{id}/cancellation", produces = "application/json")
  @ApiResponse(
      responseCode = "200",
      description = "Pedido cancelado",
      headers =
          @Header(
              name = "ETag",
              description = "Versión final del pedido entre comillas",
              schema = @Schema(type = "string", example = "\"2\"")))
  public ResponseEntity<OrderResponse> cancel(@PathVariable("id") String orderId) {
    OrderDetail order =
        cancelOrderUseCase.cancel(new CancelOrderCommand(OrderWebMapper.orderId(orderId), null));
    return ResponseEntity.ok()
        .eTag("\"" + order.version() + "\"")
        .body(OrderWebMapper.response(order));
  }
}
