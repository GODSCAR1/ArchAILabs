package com.codeja.master_acdc.catalog.infrastructure.adapters.in.web;

import static org.assertj.core.api.Assertions.assertThat;

import com.codeja.master_acdc.catalog.domain.model.CatalogPrice;
import com.codeja.master_acdc.catalog.domain.model.CatalogProductSummary;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;

class CatalogInternalWebMapperTest {
  @Test
  void should_map_products_when_lookup_returns_results() {
    var id = UUID.randomUUID();
    assertThat(
            CatalogInternalWebMapper.products(
                List.of(new CatalogProductSummary(id, "SKU", "Name"))))
        .containsExactly(new CatalogInternalWebMapper.ProductResponse(id, "SKU", "Name"));
  }

  @Test
  void should_map_prices_when_internal_requests_are_converted() {
    var id = UUID.randomUUID();

    assertThat(CatalogInternalWebMapper.prices(List.of(new CatalogPrice(id, "SKU", 100))))
        .containsExactly(new CatalogInternalWebMapper.PriceResponse(id, "SKU", 100));
  }
}
