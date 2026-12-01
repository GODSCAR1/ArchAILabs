package com.codeja.master_acdc.catalog.infrastructure.adapters.out.mongo;

import static org.assertj.core.api.Assertions.assertThat;

import com.codeja.master_acdc.IntegrationTest;
import com.codeja.master_acdc.catalog.domain.model.CatalogProductSummary;
import com.codeja.master_acdc.catalog.domain.model.ProductStatus;
import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.data.mongodb.core.MongoTemplate;

class CatalogProductLookupMongoAdapterIT extends IntegrationTest {
  @Autowired private MongoTemplate mongo;

  @Test
  @DisplayName("Productos existentes y ausentes")
  void should_return_only_existing_products_when_ids_include_missing_products() {
    UUID id = UUID.randomUUID();
    mongo.insert(
        new CatalogProduct(
            id,
            "SKU-NAME",
            "Nombre actual",
            250,
            ProductStatus.ACTIVE,
            Instant.parse("2026-01-01T00:00:00Z"),
            0,
            new CategoryRef(UUID.randomUUID(), "Categoría"),
            List.of(),
            Map.of(),
            0,
            new RatingSummary(BigDecimal.ZERO, 0),
            List.of()));
    assertThat(
            new CatalogProductLookupMongoAdapter(mongo).findByIds(List.of(id, UUID.randomUUID())))
        .containsExactly(new CatalogProductSummary(id, "SKU-NAME", "Nombre actual"));
  }

  @Test
  @DisplayName("Ningún producto encontrado")
  void should_return_empty_when_no_products_exist() {
    assertThat(new CatalogProductLookupMongoAdapter(mongo).findByIds(List.of(UUID.randomUUID())))
        .isEmpty();
  }
}
