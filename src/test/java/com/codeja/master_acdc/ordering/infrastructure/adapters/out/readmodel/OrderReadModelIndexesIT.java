package com.codeja.master_acdc.ordering.infrastructure.adapters.out.readmodel;

import static org.assertj.core.api.Assertions.assertThat;

import com.codeja.master_acdc.ordering.OrderProjectionTestSupport;
import java.util.List;
import org.bson.Document;
import org.junit.jupiter.api.Test;

class OrderReadModelIndexesIT extends OrderProjectionTestSupport {
  @Test
  void should_use_only_scope_indexes_when_original_and_rebuild_collections_are_queried() {
    for (String collection : List.of("order_summaries", "order_summaries_v2")) {
      new OrderReadModelIndexInitializer(mongo, collection, "order_details").initialize();
      for (int i = 0; i < 150; i++) {
        mongo.insert(
            new OrderSummaryDocument(
                java.util.UUID.randomUUID(),
                i < 75 ? customer : java.util.UUID.randomUUID(),
                "Ana",
                1,
                3,
                AT,
                com.codeja.master_acdc.ordering.domain.model.OrderStatus.PAID,
                1,
                true),
            collection);
      }
      var indexes = mongo.getCollection(collection).listIndexes().into(new java.util.ArrayList<>());
      assertThat(indexes)
          .extracting(d -> d.getString("name"))
          .containsExactlyInAnyOrder("_id_", "order_summary_global", "order_summary_own");
      assertIndex(indexes, "order_summary_global", new Document("status", 1).append("_id", 1));
      assertIndex(
          indexes,
          "order_summary_own",
          new Document("customerId", 1).append("status", 1).append("_id", 1));
      assertExplain(
          collection,
          "order_summary_global",
          new Document("status", "PAID").append("snapshotComplete", true));
      assertExplain(
          collection,
          "order_summary_own",
          new Document("customerId", customer)
              .append("status", "PAID")
              .append("snapshotComplete", true));
    }
  }

  private void assertIndex(List<Document> indexes, String name, Document keys) {
    var index =
        indexes.stream().filter(i -> name.equals(i.getString("name"))).findFirst().orElseThrow();
    assertThat(index.get("key", Document.class)).isEqualTo(keys);
    assertThat(index.get("partialFilterExpression", Document.class))
        .isEqualTo(new Document("snapshotComplete", true));
  }

  private void assertExplain(String collection, String index, Document filter) {
    var explained =
        mongo.executeCommand(
            new Document(
                    "explain",
                    new Document("find", collection)
                        .append("filter", filter)
                        .append("sort", new Document("_id", 1))
                        .append("hint", index))
                .append("verbosity", "executionStats"));
    assertThat(
            explained
                .get("queryPlanner", Document.class)
                .get("winningPlan", Document.class)
                .toJson())
        .contains("\"IXSCAN\"", index)
        .doesNotContain("\"COLLSCAN\"");
    assertThat(explained.get("executionStats", Document.class).getInteger("nReturned"))
        .isPositive();
  }
}
