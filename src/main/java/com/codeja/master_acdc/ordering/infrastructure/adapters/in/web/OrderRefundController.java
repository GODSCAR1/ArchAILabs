package com.codeja.master_acdc.ordering.infrastructure.adapters.in.web;

import com.codeja.master_acdc.ordering.application.port.RefundOrderCommand;
import com.codeja.master_acdc.ordering.application.port.RefundOrderUseCase;
import io.swagger.v3.oas.annotations.headers.Header;
import io.swagger.v3.oas.annotations.media.Schema;
import io.swagger.v3.oas.annotations.responses.ApiResponse;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
class OrderRefundController {
  private final RefundOrderUseCase refund;

  public OrderRefundController(RefundOrderUseCase refund) {
    this.refund = refund;
  }

  @PostMapping(value = "/api/orders/{id}/refund", produces = "application/json")
  @ApiResponse(
      responseCode = "200",
      description = "Pedido reembolsado",
      headers =
          @Header(
              name = "ETag",
              description = "Versión final del pedido entre comillas",
              schema = @Schema(type = "string", example = "\"4\"")))
  public ResponseEntity<OrderResponse> refund(@PathVariable String id) {
    var order = refund.refund(new RefundOrderCommand(OrderWebMapper.orderId(id)));
    return ResponseEntity.ok()
        .eTag("\"" + order.version() + "\"")
        .body(OrderWebMapper.response(order));
  }
}
