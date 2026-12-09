package com.codeja.master_acdc.ordering;

import static org.assertj.core.api.Assertions.assertThat;

import com.codeja.master_acdc.IntegrationTest;
import com.codeja.master_acdc.ordering.application.port.OrderSupportDetail;
import com.codeja.master_acdc.ordering.infrastructure.adapters.out.readmodel.MongoOrderSupport;
import java.time.Instant;
import java.util.Date;
import java.util.List;
import java.util.UUID;
import org.bson.Document;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.data.mongodb.core.MongoTemplate;

class OrderSupportQueryMongoIT extends IntegrationTest {
  private static final Instant AT = Instant.parse("2026-12-07T10:15:30Z");
  @Autowired private MongoTemplate mongo;

  @Test
  void should_return_empty_when_view_is_absent() {
    assertThat(new MongoOrderSupport(mongo, "order_details").findById(UUID.randomUUID())).isEmpty();
    assertThat(new MongoOrderSupport(mongo, "order_details").findById(null)).isEmpty();
  }

  @Test
  void should_mark_incomplete_when_only_skeleton_exists() {
    UUID id = UUID.randomUUID();
    mongo.insert(skeleton(id), "order_details");
    var detail = new MongoOrderSupport(mongo, "order_details").findById(id).orElseThrow();
    assertThat(detail.snapshotComplete()).isFalse();
    assertThat(detail.history()).isEmpty();
    assertThat(detail.saga()).isEmpty();
  }

  @Test
  void should_mix_legacy_and_enriched_history_when_states_overlap() {
    UUID id = UUID.randomUUID();
    Document document = complete(id);
    document.append(
        "history",
        List.of(
            new Document("status", "PENDING").append("at", Date.from(AT.minusSeconds(60))),
            new Document("status", "PENDING").append("at", Date.from(AT))));
    document.append(
        "eventHistory",
        List.of(
            new Document("eventId", UUID.randomUUID())
                .append("type", "OrderPlaced")
                .append("occurredAt", Date.from(AT))
                .append("aggregateVersion", 1)));
    mongo.insert(document, "order_details");

    OrderSupportDetail detail =
        new MongoOrderSupport(mongo, "order_details").findById(id).orElseThrow();

    assertThat(detail.history()).hasSize(2);
    assertThat(detail.history().stream().filter(entry -> entry.legacyStatus() != null))
        .singleElement()
        .satisfies(entry -> assertThat(entry.legacyStatus()).isEqualTo("PENDING"));
    assertThat(detail.history().stream().filter(entry -> entry.type() != null))
        .singleElement()
        .satisfies(entry -> assertThat(entry.type()).isEqualTo("OrderPlaced"));
    assertThat(detail.saga()).isEmpty();
  }

  private static Document skeleton(UUID id) {
    return new Document("_id", id)
        .append("status", "PENDING")
        .append("version", 0)
        .append("snapshotComplete", false);
  }

  private static Document complete(UUID id) {
    return new Document("_id", id)
        .append("status", "REJECTED")
        .append("version", 2)
        .append("snapshotComplete", true);
  }
}
