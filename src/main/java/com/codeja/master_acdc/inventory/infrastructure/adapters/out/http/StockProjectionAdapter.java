package com.codeja.master_acdc.inventory.infrastructure.adapters.out.http;

import com.codeja.master_acdc.inventory.api.StockProjection;
import com.codeja.master_acdc.inventory.domain.port.StockAvailability;
import java.util.List;
import java.util.UUID;

public final class StockProjectionAdapter implements StockProjection {
  private final StockAvailability stock;
  private final CatalogStockClient catalog;

  public StockProjectionAdapter(StockAvailability stock, CatalogStockClient catalog) {
    this.stock = stock;
    this.catalog = catalog;
  }

  @Override
  public void publish(List<UUID> productIds) {
    if (productIds.isEmpty()) {
      return;
    }
    var availability = stock.findByProductIds(productIds);
    catalog.publish(
        productIds.stream()
            .distinct()
            .map(id -> new CatalogStockClient.StockEntry(id, availability.getOrDefault(id, 0)))
            .toList());
  }
}
