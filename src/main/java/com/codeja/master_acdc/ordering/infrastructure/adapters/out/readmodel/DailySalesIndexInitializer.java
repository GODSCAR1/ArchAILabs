package com.codeja.master_acdc.ordering.infrastructure.adapters.out.readmodel;

import org.springframework.data.domain.Sort;
import org.springframework.data.mongodb.core.MongoTemplate;
import org.springframework.data.mongodb.core.index.Index;

public final class DailySalesIndexInitializer {
  static final String SALE_DAY_INDEX = "daily_sales_contributions_sale_day";
  private final MongoTemplate mongo;
  private final String contributions;
  private final String days;

  public DailySalesIndexInitializer(MongoTemplate mongo, String contributions, String days) {
    this.mongo = mongo;
    this.contributions = contributions;
    this.days = days;
  }

  public void initialize() {
    if (!mongo.collectionExists(contributions)) {
      mongo.createCollection(contributions);
    }
    if (!mongo.collectionExists(days)) {
      mongo.createCollection(days);
    }
    mongo
        .indexOps(contributions)
        .createIndex(new Index().on("saleDay", Sort.Direction.ASC).named(SALE_DAY_INDEX));
  }
}
