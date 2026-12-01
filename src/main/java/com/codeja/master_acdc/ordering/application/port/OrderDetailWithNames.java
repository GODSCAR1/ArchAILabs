package com.codeja.master_acdc.ordering.application.port;

import java.util.Map;
import java.util.UUID;

public record OrderDetailWithNames(
    OrderDetail order, boolean catalogAvailable, Map<UUID, String> names) {
  public OrderDetailWithNames {
    names = Map.copyOf(names);
  }
}
