package com.codeja.master_acdc.catalog.application;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import com.codeja.master_acdc.catalog.domain.model.CatalogProductSummary;
import com.codeja.master_acdc.catalog.domain.port.CatalogProductLookup;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

class FindCatalogProductsServiceTest {
  @Test
  @DisplayName("Devuelve los productos encontrados")
  void should_return_products_when_lookup_finds_products() {
    var lookup = mock(CatalogProductLookup.class);
    var id = UUID.randomUUID();
    var product = new CatalogProductSummary(id, "SKU", "Producto");
    when(lookup.findByIds(List.of(id))).thenReturn(List.of(product));
    assertThat(new FindCatalogProductsService(lookup).findByIds(List.of(id)))
        .containsExactly(product);
  }
}
