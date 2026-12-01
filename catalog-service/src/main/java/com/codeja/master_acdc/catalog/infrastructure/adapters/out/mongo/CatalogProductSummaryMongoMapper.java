package com.codeja.master_acdc.catalog.infrastructure.adapters.out.mongo;

import com.codeja.master_acdc.catalog.domain.model.CatalogProductSummary;

final class CatalogProductSummaryMongoMapper {
  private CatalogProductSummaryMongoMapper() {}

  static CatalogProductSummary toDomain(CatalogProductSummaryMongoView view) {
    return new CatalogProductSummary(view.id(), view.sku(), view.name());
  }
}
