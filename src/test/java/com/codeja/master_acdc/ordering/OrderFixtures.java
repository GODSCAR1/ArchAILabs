package com.codeja.master_acdc.ordering;

import com.codeja.master_acdc.ordering.domain.model.OrderCreation;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.Map;

public final class OrderFixtures {
  public static final Instant NOW = Instant.parse("2026-12-01T10:00:00Z");
  public static final Clock CLOCK = Clock.fixed(NOW, ZoneOffset.UTC);
  public static final OrderCreation CREATION = new OrderCreation(null, Map.of(), NOW);

  private OrderFixtures() {}
}
