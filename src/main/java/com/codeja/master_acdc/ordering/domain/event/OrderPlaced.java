package com.codeja.master_acdc.ordering.domain.event;

import com.codeja.master_acdc.ordering.domain.model.OrderCreation;
import com.codeja.master_acdc.ordering.domain.model.OrderLine;
import java.util.List;
import java.util.UUID;

public record OrderPlaced(
    UUID orderId,
    UUID customerId,
    int aggregateVersion,
    OrderCreation creation,
    List<OrderLine> lines)
    implements OrderEvent {
  public OrderPlaced {
    lines = List.copyOf(lines);
  }
}
