package com.codeja.master_acdc.catalog.infrastructure.adapters.out.mongo;

import static org.assertj.core.api.Assertions.assertThat;

import com.codeja.master_acdc.catalog.domain.model.CatalogPrice;
import java.util.UUID;
import org.junit.jupiter.api.Test;

class CatalogPriceMongoMapperTest {
  @Test
  void should_map_price_when_mongo_projection_is_read() {
    UUID id = UUID.randomUUID();
    assertThat(CatalogPriceMongoMapper.toDomain(new CatalogPriceMongoView(id, "SKU", 100)))
        .isEqualTo(new CatalogPrice(id, "SKU", 100));
  }
}
