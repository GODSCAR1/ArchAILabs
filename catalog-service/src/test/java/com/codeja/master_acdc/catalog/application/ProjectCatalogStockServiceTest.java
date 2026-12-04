package com.codeja.master_acdc.catalog.application;

import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.codeja.master_acdc.catalog.domain.event.ProductChanged;
import com.codeja.master_acdc.catalog.domain.model.StockLevel;
import com.codeja.master_acdc.catalog.domain.port.ProductChangedPublisher;
import com.codeja.master_acdc.catalog.domain.port.ProjectStock;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;

class ProjectCatalogStockServiceTest {
  @Test
  void should_publish_product_change_when_stock_projection_updates_product() {
    var repository = mock(ProjectStock.class);
    var publisher = mock(ProductChangedPublisher.class);
    var levels = List.of(new StockLevel(UUID.randomUUID(), 5, 1));
    when(repository.update(levels)).thenReturn(List.of("SKU"));

    new ProjectCatalogStockService(repository, publisher).project(levels);

    verify(publisher).publish(new ProductChanged("SKU"));
  }
}
