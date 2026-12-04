package com.codeja.master_acdc.catalog.infrastructure.adapters.out.mongo;

import static org.assertj.core.api.Assertions.assertThat;

import com.codeja.master_acdc.IntegrationTest;
import com.codeja.master_acdc.catalog.domain.model.ProductSales;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.data.mongodb.core.MongoTemplate;

class BestSellersMongoAdapterIT extends IntegrationTest {
  private static final Instant OCCURRED_AT = Instant.parse("2026-12-03T10:15:30Z");

  @Autowired private MongoTemplate mongo;

  @Test
  @DisplayName("Un producto con unidades negativas no aparece en el ranking")
  void should_exclude_negative_units_when_reading_best_sellers() {
    UUID negative = insert(-2);
    UUID zero = insert(0);
    UUID sold = insert(5);

    List<ProductSales> ranking = new BestSellersMongoAdapter(mongo).findTop(10);

    assertThat(ranking).extracting(ProductSales::productId).containsExactly(sold, zero);
    assertThat(ranking).extracting(ProductSales::productId).doesNotContain(negative);
  }

  private UUID insert(long unitsSold) {
    UUID productId = UUID.randomUUID();
    mongo.save(new ProductSalesDocument(productId, unitsSold, 0, OCCURRED_AT, List.of()));
    return productId;
  }
}
