package com.codeja.master_acdc.catalog.application;

import com.codeja.master_acdc.catalog.application.port.FindCatalogPricesUseCase;
import com.codeja.master_acdc.catalog.domain.model.CatalogPrice;
import com.codeja.master_acdc.catalog.domain.port.CatalogPrices;
import java.util.List;
import java.util.UUID;

public final class FindCatalogPricesService implements FindCatalogPricesUseCase {
  private final CatalogPrices prices;

  public FindCatalogPricesService(CatalogPrices prices) {
    this.prices = prices;
  }

  @Override
  public List<CatalogPrice> findByIds(List<UUID> ids) {
    return prices.findByIds(ids);
  }
}
