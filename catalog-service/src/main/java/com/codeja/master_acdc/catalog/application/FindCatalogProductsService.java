package com.codeja.master_acdc.catalog.application;

import com.codeja.master_acdc.catalog.application.port.FindCatalogProductsUseCase;
import com.codeja.master_acdc.catalog.domain.model.CatalogProductSummary;
import com.codeja.master_acdc.catalog.domain.port.CatalogProductLookup;
import java.util.List;
import java.util.UUID;

public final class FindCatalogProductsService implements FindCatalogProductsUseCase {
  private final CatalogProductLookup products;

  public FindCatalogProductsService(CatalogProductLookup products) {
    this.products = products;
  }

  @Override
  public List<CatalogProductSummary> findByIds(List<UUID> ids) {
    return products.findByIds(ids);
  }
}
