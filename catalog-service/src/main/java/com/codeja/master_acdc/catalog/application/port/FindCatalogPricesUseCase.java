package com.codeja.master_acdc.catalog.application.port;

import com.codeja.master_acdc.catalog.domain.model.CatalogPrice;
import java.util.List;
import java.util.UUID;

public interface FindCatalogPricesUseCase {
  List<CatalogPrice> findByIds(List<UUID> ids);
}
