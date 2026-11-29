package com.codeja.master_acdc.catalog.application;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import com.codeja.master_acdc.catalog.domain.model.CatalogPrice;
import com.codeja.master_acdc.catalog.domain.port.CatalogPrices;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;

class FindCatalogPricesServiceTest {
  @Test
  void should_return_prices_when_repository_finds_products() {
    var repository = mock(CatalogPrices.class);
    var id = UUID.randomUUID();
    var price = new CatalogPrice(id, "SKU", 100);
    when(repository.findByIds(List.of(id))).thenReturn(List.of(price));

    assertThat(new FindCatalogPricesService(repository).findByIds(List.of(id)))
        .containsExactly(price);
  }
}
