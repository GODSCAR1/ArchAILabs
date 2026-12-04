package com.codeja.master_acdc.catalog.infrastructure.adapters.in.web;

import com.codeja.master_acdc.catalog.application.port.FindCatalogPricesUseCase;
import com.codeja.master_acdc.catalog.application.port.FindCatalogProductsUseCase;
import com.codeja.master_acdc.catalog.infrastructure.adapters.in.web.CatalogInternalWebMapper.PriceResponse;
import com.codeja.master_acdc.catalog.infrastructure.adapters.in.web.CatalogInternalWebMapper.ProductResponse;
import java.util.List;
import java.util.UUID;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/internal/catalog")
class CatalogInternalController {
  private final FindCatalogPricesUseCase prices;
  private final FindCatalogProductsUseCase products;

  CatalogInternalController(FindCatalogPricesUseCase prices, FindCatalogProductsUseCase products) {
    this.prices = prices;
    this.products = products;
  }

  @GetMapping(value = "/products", produces = "application/json")
  List<ProductResponse> products(@RequestParam List<UUID> ids) {
    return CatalogInternalWebMapper.products(products.findByIds(ids));
  }

  @GetMapping(value = "/prices", produces = "application/json")
  List<PriceResponse> prices(@RequestParam List<UUID> ids) {
    return CatalogInternalWebMapper.prices(prices.findByIds(ids));
  }
}
