package com.codeja.master_acdc.inventory.infrastructure.adapters.out.http;

import java.util.List;
import java.util.UUID;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.service.annotation.PutExchange;

public interface CatalogStockClient {
  @PutExchange("/internal/catalog/stock")
  void publish(@RequestBody List<StockEntry> entries);

  record StockEntry(UUID productId, int available) {}
}
