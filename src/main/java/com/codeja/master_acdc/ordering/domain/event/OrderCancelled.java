package com.codeja.master_acdc.ordering.domain.event;

import com.codeja.master_acdc.ordering.domain.model.OrderLine;
import com.codeja.master_acdc.ordering.domain.model.OrderStatus;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import org.jspecify.annotations.Nullable;

/** Hecho de negocio: un pedido ha sido cancelado y su stock debe liberarse. */
public record OrderCancelled(
    UUID orderId,
    List<OrderLine> lines,
    @Nullable Integer aggregateVersion,
    @Nullable Instant occurredAt,
    @Nullable OrderStatus fromStatus)
    implements OrderEvent {

  public OrderCancelled {
    lines = List.copyOf(lines);
  }
}
