package com.codeja.master_acdc.ordering.domain.event;

import com.codeja.master_acdc.ordering.domain.checkout.OrderRejection;
import com.codeja.master_acdc.ordering.domain.model.OrderLine;
import java.time.Instant;
import java.util.List;
import java.util.UUID;

/** Hecho de negocio: la compra terminó y el pedido se rechazó con su motivo original. */
public record OrderRejected(
    UUID orderId,
    List<OrderLine> lines,
    int aggregateVersion,
    Instant occurredAt,
    OrderRejection rejection)
    implements OrderEvent {

  public OrderRejected {
    lines = List.copyOf(lines);
  }
}
