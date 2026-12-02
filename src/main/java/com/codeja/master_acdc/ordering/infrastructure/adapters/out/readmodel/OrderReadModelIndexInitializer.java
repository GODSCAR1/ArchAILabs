package com.codeja.master_acdc.ordering.infrastructure.adapters.out.readmodel;

import org.springframework.data.domain.Sort;
import org.springframework.data.mongodb.core.MongoTemplate;
import org.springframework.data.mongodb.core.index.Index;
import org.springframework.data.mongodb.core.index.PartialIndexFilter;
import org.springframework.data.mongodb.core.query.Criteria;

public final class OrderReadModelIndexInitializer {
  private final MongoTemplate mongo;
  private final String summaries;
  private final String details;

  public OrderReadModelIndexInitializer(MongoTemplate mongo, String summaries, String details) {
    this.mongo = mongo;
    this.summaries = summaries;
    this.details = details;
  }

  public void initialize() {
    if (!mongo.collectionExists(details)) {
      mongo.createCollection(details);
    }
    var complete = PartialIndexFilter.of(Criteria.where("snapshotComplete").is(true));
    mongo
        .indexOps(summaries)
        .createIndex(
            new Index()
                .on("status", Sort.Direction.ASC)
                .on("_id", Sort.Direction.ASC)
                .named("order_summary_global")
                .partial(complete));
    mongo
        .indexOps(summaries)
        .createIndex(
            new Index()
                .on("customerId", Sort.Direction.ASC)
                .on("status", Sort.Direction.ASC)
                .on("_id", Sort.Direction.ASC)
                .named("order_summary_own")
                .partial(complete));
  }
}
