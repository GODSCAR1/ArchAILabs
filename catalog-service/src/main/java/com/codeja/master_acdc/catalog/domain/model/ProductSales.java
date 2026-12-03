package com.codeja.master_acdc.catalog.domain.model;

import java.time.Instant;
import java.util.UUID;

/** Fila de la vista de ventas: unidades vendidas y reservadas por producto. */
public record ProductSales(UUID productId, long unitsSold, long reserved, Instant lastOrderAt) {

  public ProductSales {
    if (productId == null || lastOrderAt == null) {
      throw new IllegalArgumentException("invalid product sales row");
    }
  }
}
