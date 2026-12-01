package com.codeja.master_acdc.catalog.application.port;

import com.codeja.master_acdc.catalog.domain.model.CatalogProductSummary;
import java.util.List;
import java.util.UUID;

public interface FindCatalogProductsUseCase {
  List<CatalogProductSummary> findByIds(List<UUID> ids);
}
