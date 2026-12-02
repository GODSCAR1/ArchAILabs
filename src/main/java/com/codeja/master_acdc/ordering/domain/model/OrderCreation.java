package com.codeja.master_acdc.ordering.domain.model;

import java.time.Instant;
import java.util.Map;
import java.util.UUID;
import org.jspecify.annotations.Nullable;

/** Nombres disponibles al crear; una clave ausente representa un nombre desconocido. */
public record OrderCreation(
    @Nullable String customerName, Map<UUID, String> productNames, Instant placedAt) {
  public OrderCreation {
    productNames = Map.copyOf(productNames);
  }
}
