package com.codeja.master_acdc.catalog.infrastructure.adapters.in.web;

import com.codeja.master_acdc.catalog.domain.model.CatalogPrice;
import com.codeja.master_acdc.catalog.domain.model.CatalogProductSummary;
import io.swagger.v3.oas.annotations.media.Schema;
import java.util.List;
import java.util.UUID;

final class CatalogInternalWebMapper {
  private CatalogInternalWebMapper() {}

  static List<PriceResponse> prices(List<CatalogPrice> prices) {
    return prices.stream()
        .map(price -> new PriceResponse(price.id(), price.sku(), price.price()))
        .toList();
  }

  static List<ProductResponse> products(List<CatalogProductSummary> products) {
    return products.stream()
        .map(product -> new ProductResponse(product.id(), product.sku(), product.name()))
        .toList();
  }

  record ProductResponse(
      @Schema(requiredMode = Schema.RequiredMode.REQUIRED) UUID id,
      @Schema(requiredMode = Schema.RequiredMode.REQUIRED) String sku,
      @Schema(requiredMode = Schema.RequiredMode.REQUIRED) String name) {}

  record PriceResponse(
      @Schema(requiredMode = Schema.RequiredMode.REQUIRED) UUID id,
      @Schema(requiredMode = Schema.RequiredMode.REQUIRED) String sku,
      @Schema(requiredMode = Schema.RequiredMode.REQUIRED) long amount) {}
}
