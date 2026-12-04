package com.codeja.master_acdc.ordering.domain.event;

import com.codeja.master_acdc.ordering.domain.model.OrderLine;
import com.codeja.master_acdc.ordering.domain.model.OrderStatus;
import java.time.Instant;
import java.util.List;
import java.util.UUID;

public record OrderRefunded(
    UUID orderId,
    List<OrderLine> lines,
    int aggregateVersion,
    Instant occurredAt,
    OrderStatus fromStatus)
    implements OrderEvent {

  public OrderRefunded {
    lines = List.copyOf(lines);
  }
}
