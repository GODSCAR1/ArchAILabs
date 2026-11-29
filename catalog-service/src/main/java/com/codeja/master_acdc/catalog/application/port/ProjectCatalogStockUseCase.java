package com.codeja.master_acdc.catalog.application.port;

import com.codeja.master_acdc.catalog.domain.model.StockLevel;
import java.util.List;

public interface ProjectCatalogStockUseCase {
  void project(List<StockLevel> levels);
}
