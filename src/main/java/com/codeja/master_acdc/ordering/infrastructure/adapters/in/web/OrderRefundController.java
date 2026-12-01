package com.codeja.master_acdc.ordering.infrastructure.adapters.in.web;

import com.codeja.master_acdc.ordering.application.port.RefundOrderCommand;
import com.codeja.master_acdc.ordering.application.port.RefundOrderUseCase;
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
  public OrderResponse refund(@PathVariable String id) {
    return OrderWebMapper.response(
        refund.refund(new RefundOrderCommand(OrderWebMapper.orderId(id))));
  }
}
