package com.codeja.master_acdc.catalog.infrastructure.adapters.out.mongo;

import com.codeja.master_acdc.catalog.domain.model.CatalogPrice;

final class CatalogPriceMongoMapper {
  private CatalogPriceMongoMapper() {}

  static CatalogPrice toDomain(CatalogPriceMongoView view) {
    return new CatalogPrice(view.id(), view.sku(), view.price());
  }
}
