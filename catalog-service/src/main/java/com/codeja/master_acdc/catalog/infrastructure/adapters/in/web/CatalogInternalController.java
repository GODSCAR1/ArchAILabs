package com.codeja.master_acdc.catalog.infrastructure.adapters.in.web;

import com.codeja.master_acdc.catalog.application.port.FindCatalogPricesUseCase;
import com.codeja.master_acdc.catalog.application.port.FindCatalogProductsUseCase;
import com.codeja.master_acdc.catalog.application.port.ProjectCatalogStockUseCase;
import com.codeja.master_acdc.catalog.infrastructure.adapters.in.web.CatalogInternalWebMapper.PriceResponse;
import com.codeja.master_acdc.catalog.infrastructure.adapters.in.web.CatalogInternalWebMapper.ProductResponse;
import com.codeja.master_acdc.catalog.infrastructure.adapters.in.web.CatalogInternalWebMapper.StockRequest;
import jakarta.validation.Valid;
import java.util.List;
import java.util.UUID;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/internal/catalog")
class CatalogInternalController {
  private final FindCatalogPricesUseCase prices;
  private final FindCatalogProductsUseCase products;
  private final ProjectCatalogStockUseCase stock;

  CatalogInternalController(
      FindCatalogPricesUseCase prices,
      FindCatalogProductsUseCase products,
      ProjectCatalogStockUseCase stock) {
    this.prices = prices;
    this.products = products;
    this.stock = stock;
  }

  @GetMapping(value = "/products", produces = "application/json")
  List<ProductResponse> products(@RequestParam List<UUID> ids) {
    return CatalogInternalWebMapper.products(products.findByIds(ids));
  }

  @GetMapping(value = "/prices", produces = "application/json")
  List<PriceResponse> prices(@RequestParam List<UUID> ids) {
    return CatalogInternalWebMapper.prices(prices.findByIds(ids));
  }

  @PutMapping("/stock")
  @ResponseStatus(HttpStatus.NO_CONTENT)
  void stock(@RequestBody List<@Valid StockRequest> levels) {
    stock.project(CatalogInternalWebMapper.stock(levels));
  }
}
