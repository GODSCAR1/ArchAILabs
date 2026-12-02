package com.codeja.master_acdc.ordering.application.port;

import com.codeja.master_acdc.ordering.domain.model.OrderStatus;
import java.util.List;
import java.util.UUID;

public record OrderDetailWithNames(
    UUID id, OrderStatus status, List<Line> lines, int version, boolean catalogAvailable) {
  public OrderDetailWithNames {
    lines = List.copyOf(lines);
  }

  public record Line(UUID productId, int quantity, String productName) {}
}
