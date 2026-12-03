package com.codeja.master_acdc.catalog.domain.model;

import java.time.Instant;
import java.util.List;
import java.util.UUID;

/** Efecto de negocio que un evento de Pedidos aplica sobre la vista de ventas. */
public record ProjectOrderEventCommand(
    SalesAction action, UUID eventId, Instant occurredAt, List<Line> lines) {

  public ProjectOrderEventCommand {
    if (action == null || eventId == null || occurredAt == null) {
      throw new IllegalArgumentException("invalid order event command");
    }
    lines = List.copyOf(lines);
  }

  /** Los cuatro efectos posibles sobre la vista. */
  public enum SalesAction {
    RESERVE,
    SELL,
    RELEASE,
    REVERT
  }

  /** Producto y cantidad de una línea del pedido; sin datos personales ni nombres. */
  public record Line(UUID productId, int quantity) {
    public Line {
      if (productId == null) {
        throw new IllegalArgumentException("product id is required");
      }
      if (quantity < 1) {
        throw new IllegalArgumentException("quantity must be positive");
      }
    }
  }
}
