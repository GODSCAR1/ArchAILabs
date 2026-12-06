package com.codeja.master_acdc.ordering.domain.event;

import com.codeja.master_acdc.ordering.domain.model.OrderConfirmation;
import com.codeja.master_acdc.ordering.domain.model.OrderLine;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import org.jspecify.annotations.Nullable;

public record OrderConfirmed(
    UUID orderId,
    List<OrderLine> lines,
    @Nullable Integer aggregateVersion,
    @Nullable Instant occurredAt,
    @Nullable OrderConfirmation confirmation)
    implements OrderEvent {
  public OrderConfirmed {
    lines = List.copyOf(lines);
  }
}
