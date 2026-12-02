package com.codeja.master_acdc.ordering.domain.event;

import java.time.Instant;
import java.util.List;
import java.util.UUID;
import org.jspecify.annotations.Nullable;

public record OrderConfirmed(
    UUID orderId,
    List<UUID> productIds,
    @Nullable Integer aggregateVersion,
    @Nullable Instant occurredAt)
    implements OrderEvent {
  public OrderConfirmed {
    productIds = List.copyOf(productIds);
  }
}
