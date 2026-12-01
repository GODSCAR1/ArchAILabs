package com.codeja.master_acdc.ordering.infrastructure.adapters.out.catalog;

import java.util.List;
import java.util.UUID;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.service.annotation.GetExchange;

public interface CatalogProductsClient {
  @GetExchange("/internal/catalog/products")
  List<Product> products(@RequestParam("ids") List<UUID> ids);

  record Product(UUID id, String sku, String name) {}
}
