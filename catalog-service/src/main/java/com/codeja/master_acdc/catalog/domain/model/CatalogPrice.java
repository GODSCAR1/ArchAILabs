package com.codeja.master_acdc.catalog.domain.model;

import java.util.UUID;

public record CatalogPrice(UUID id, String sku, long price) {
  public CatalogPrice {
    if (id == null || sku == null || sku.isBlank() || price < 0) {
      throw new IllegalArgumentException("invalid catalog price");
    }
  }
}
