package com.codeja.master_acdc.catalog.infrastructure.adapters.out.mongo;

import static org.assertj.core.api.Assertions.assertThat;

import com.codeja.master_acdc.catalog.domain.model.CatalogProductSummary;
import java.util.UUID;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

class CatalogProductSummaryMongoMapperTest {
  @Test
  @DisplayName("Convierte la proyección de producto")
  void should_map_product_when_projection_is_present() {
    var id = UUID.randomUUID();
    assertThat(
            CatalogProductSummaryMongoMapper.toDomain(
                new CatalogProductSummaryMongoView(id, "SKU", "Nombre")))
        .isEqualTo(new CatalogProductSummary(id, "SKU", "Nombre"));
  }
}
