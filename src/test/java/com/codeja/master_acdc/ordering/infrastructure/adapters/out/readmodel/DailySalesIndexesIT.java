package com.codeja.master_acdc.ordering.infrastructure.adapters.out.readmodel;

import static org.assertj.core.api.Assertions.assertThat;

import com.codeja.master_acdc.IntegrationTest;
import java.math.BigDecimal;
import java.time.Instant;
import java.util.ArrayList;
import java.util.UUID;
import org.bson.Document;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.data.mongodb.core.MongoTemplate;

class DailySalesIndexesIT extends IntegrationTest {
  private static final String CONTRIBUTIONS = "daily_sales_contributions";
  private static final String DAYS = "daily_sales";
  private static final Instant AT = Instant.parse("2026-12-01T10:00:00Z");
  @Autowired private DailySalesIndexInitializer initializer;
  @Autowired private MongoTemplate mongo;

  @Test
  void should_initialize_both_collections_and_index_when_projection_starts() {
    initializer.initialize();
    assertThat(mongo.collectionExists(CONTRIBUTIONS)).isTrue();
    assertThat(mongo.collectionExists(DAYS)).isTrue();
    var indexes = new ArrayList<Document>();
    mongo.getCollection(CONTRIBUTIONS).listIndexes().into(indexes);
    assertThat(indexes)
        .extracting(index -> index.getString("name"))
        .containsExactlyInAnyOrder("_id_", DailySalesIndexInitializer.SALE_DAY_INDEX);
    var saleDay =
        indexes.stream()
            .filter(
                index -> DailySalesIndexInitializer.SALE_DAY_INDEX.equals(index.getString("name")))
            .findFirst()
            .orElseThrow();
    assertThat(saleDay.get("key", Document.class)).isEqualTo(new Document("saleDay", 1));
    assertThat(mongo.getCollection(DAYS).listIndexes().into(new ArrayList<>()))
        .extracting(index -> index.getString("name"))
        .containsExactly("_id_");
  }

  @Test
  void should_use_sale_day_index_when_daily_filter_runs_on_real_data() {
    initializer.initialize();
    for (int i = 0; i < 150; i++) {
      mongo.insert(
          new DailySalesContributionDocument(
              UUID.randomUUID(),
              3,
              AT,
              i < 75 ? "2026-12-01" : "2026-12-02",
              new BigDecimal("10.10")),
          CONTRIBUTIONS);
    }
    var explained =
        mongo.executeCommand(
            new Document(
                    "explain",
                    new Document("find", CONTRIBUTIONS)
                        .append("filter", new Document("saleDay", "2026-12-01")))
                .append("verbosity", "executionStats"));
    var plan = explained.get("queryPlanner", Document.class).get("winningPlan", Document.class);
    assertThat(plan.toJson())
        .contains("\"IXSCAN\"", DailySalesIndexInitializer.SALE_DAY_INDEX)
        .doesNotContain("\"COLLSCAN\"");
    assertThat(explained.get("executionStats", Document.class).getInteger("nReturned"))
        .isEqualTo(75);
  }
}
