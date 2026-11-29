package com.codeja.master_acdc.catalog.application;

import com.codeja.master_acdc.catalog.application.port.ProjectCatalogStockUseCase;
import com.codeja.master_acdc.catalog.domain.model.Product;
import com.codeja.master_acdc.catalog.domain.model.StockLevel;
import com.codeja.master_acdc.catalog.domain.port.ProductChangedPublisher;
import com.codeja.master_acdc.catalog.domain.port.ProjectStock;
import java.util.List;

public final class ProjectCatalogStockService implements ProjectCatalogStockUseCase {
  private final ProjectStock stock;
  private final ProductChangedPublisher publisher;

  public ProjectCatalogStockService(ProjectStock stock, ProductChangedPublisher publisher) {
    this.stock = stock;
    this.publisher = publisher;
  }

  @Override
  public void project(List<StockLevel> levels) {
    stock.update(levels).forEach(sku -> publisher.publish(Product.stockProjected(sku)));
  }
}
