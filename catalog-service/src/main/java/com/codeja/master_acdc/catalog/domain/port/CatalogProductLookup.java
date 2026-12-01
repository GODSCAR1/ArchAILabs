package com.codeja.master_acdc.catalog.domain.port;

import com.codeja.master_acdc.catalog.domain.model.CatalogProductSummary;
import java.util.List;
import java.util.UUID;

public interface CatalogProductLookup {
  List<CatalogProductSummary> findByIds(List<UUID> ids);
}
