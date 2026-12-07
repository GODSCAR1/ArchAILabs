package com.codeja.master_acdc.ordering.infrastructure.adapters.in.web;

import com.codeja.master_acdc.ordering.application.port.CancelOrderCommand;
import com.codeja.master_acdc.ordering.application.port.CancelOrderUseCase;
import com.codeja.master_acdc.ordering.application.port.CreateOrderUseCase;
import com.codeja.master_acdc.ordering.application.port.OrderDetail;
import com.codeja.master_acdc.ordering.application.port.PlaceOrderCommand;
import io.swagger.v3.oas.annotations.headers.Header;
import io.swagger.v3.oas.annotations.media.Schema;
import io.swagger.v3.oas.annotations.responses.ApiResponse;
import java.net.URI;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RestController;

@RestController
class OrderCommandController {

  private final CreateOrderUseCase createOrderUseCase;
  private final CancelOrderUseCase cancelOrderUseCase;

  public OrderCommandController(
      CreateOrderUseCase createOrderUseCase, CancelOrderUseCase cancelOrderUseCase) {
    this.createOrderUseCase = createOrderUseCase;
    this.cancelOrderUseCase = cancelOrderUseCase;
  }

  @PostMapping(value = "/api/orders", produces = "application/json")
  @ApiResponse(
      responseCode = "202",
      description = "Compra aceptada",
      headers = {
        @Header(
            name = "ETag",
            description = "Versión final del pedido entre comillas",
            schema = @Schema(type = "string", example = "\"1\"")),
        @Header(
            name = "Location",
            description = "Ruta de consulta del pedido",
            schema =
                @Schema(
                    type = "string",
                    example = "/api/orders/00000000-0000-0000-0000-000000000001"))
      })
  public ResponseEntity<OrderResponse> create(@RequestBody CreateOrderRequest request) {
    OrderDetail order =
        createOrderUseCase.create(new PlaceOrderCommand(null, OrderWebMapper.toLines(request)));
    return ResponseEntity.status(HttpStatus.ACCEPTED)
        .location(URI.create("/api/orders/" + order.id()))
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
