package com.codeja.master_acdc.catalog.domain.model;

import java.util.UUID;

public record StockLevel(UUID productId, int available, long stockVersion) {
  public StockLevel {
    if (productId == null || available < 0 || stockVersion < 1) {
      throw new IllegalArgumentException("invalid stock projection");
    }
  }
}
