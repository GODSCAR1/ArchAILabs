package com.codeja.master_acdc.ordering.infrastructure.adapters.in.web;

import com.codeja.master_acdc.ordering.application.port.ConfirmOrderCommand;
import com.codeja.master_acdc.ordering.application.port.ConfirmOrderUseCase;
import io.swagger.v3.oas.annotations.headers.Header;
import io.swagger.v3.oas.annotations.media.Schema;
import io.swagger.v3.oas.annotations.responses.ApiResponse;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
class OrderConfirmationController {
  private final ConfirmOrderUseCase confirmation;

  public OrderConfirmationController(ConfirmOrderUseCase confirmation) {
    this.confirmation = confirmation;
  }

  @PostMapping(value = "/api/orders/{id}/confirmation", produces = "application/json")
  @ApiResponse(
      responseCode = "200",
      description = "Pedido confirmado",
      headers =
          @Header(
              name = "ETag",
              description = "Versión final del pedido entre comillas",
              schema = @Schema(type = "string", example = "\"3\"")))
  public ResponseEntity<OrderResponse> confirm(@PathVariable("id") String id) {
    var order = confirmation.confirm(new ConfirmOrderCommand(OrderWebMapper.orderId(id), null));
    return ResponseEntity.ok()
        .eTag("\"" + order.version() + "\"")
        .body(OrderWebMapper.response(order));
  }
}
