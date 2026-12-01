package com.codeja.master_acdc.ordering.infrastructure.adapters.out.catalog;

import java.util.List;
import java.util.UUID;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.service.annotation.GetExchange;

public interface CatalogClient {
  @GetExchange("/internal/catalog/prices")
  List<ProductPrice> prices(@RequestParam("ids") List<UUID> ids);

  record ProductPrice(UUID id, String sku, long amount) {}
}
