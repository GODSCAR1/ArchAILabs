package com.codeja.master_acdc.catalog.domain.port;

import com.codeja.master_acdc.catalog.domain.model.CatalogPrice;
import java.util.List;
import java.util.UUID;

public interface CatalogPrices {
  List<CatalogPrice> findByIds(List<UUID> ids);
}
