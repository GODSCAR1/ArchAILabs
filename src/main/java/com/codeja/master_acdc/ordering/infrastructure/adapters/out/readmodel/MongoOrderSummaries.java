package com.codeja.master_acdc.ordering.infrastructure.adapters.out.readmodel;

import com.codeja.master_acdc.ordering.application.port.OrderSummaryQuery;
import com.codeja.master_acdc.ordering.domain.model.OrderListingCriteria;
import com.codeja.master_acdc.ordering.domain.model.OrderReadScope;
import com.codeja.master_acdc.ordering.domain.model.OrderSummary;
import java.text.Collator;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;
import org.springframework.data.domain.Sort;
import org.springframework.data.mongodb.core.MongoTemplate;
import org.springframework.data.mongodb.core.query.Criteria;
import org.springframework.data.mongodb.core.query.Query;

public final class MongoOrderSummaries implements OrderSummaryQuery {
  private final MongoTemplate mongo;
  private final String collection;

  public MongoOrderSummaries(MongoTemplate mongo, String collection) {
    this.mongo = mongo;
    this.collection = collection;
  }

  @Override
  public List<OrderSummary> findByStatus(OrderListingCriteria criteria) {
    if (criteria.scope() == OrderReadScope.None.INSTANCE) {
      return List.of();
    }
    var filter = Criteria.where("status").is(criteria.status()).and("snapshotComplete").is(true);
    String index = "order_summary_global";
    if (criteria.scope() instanceof OrderReadScope.Own own) {
      filter.and("customerId").is(own.customerId());
      index = "order_summary_own";
    }
    boolean idDescending = "id DESC".equals(criteria.sort());
    var query =
        Query.query(filter)
            .withHint(index)
            .with(Sort.by(idDescending ? Sort.Direction.DESC : Sort.Direction.ASC, "_id"));
    var summaries =
        mongo.find(query, OrderSummaryDocument.class, collection).stream()
            .map(OrderReadModelMongoMapper::summary);
    return criteria.sort().startsWith("id")
        ? summaries.toList()
        : summaries.sorted(comparator(criteria.sort())).toList();
  }

  private static Comparator<OrderSummary> comparator(String sort) {
    var names = Collator.getInstance(Locale.US);
    Comparator<OrderSummary> primary =
        switch (sort.substring(0, sort.indexOf(' ') < 0 ? sort.length() : sort.indexOf(' '))) {
          case "customerName" ->
              Comparator.comparing(
                  OrderSummary::customerName, Comparator.nullsLast(names::compare));
          case "lineCount" -> Comparator.comparingLong(OrderSummary::lineCount);
          case "totalUnits" -> Comparator.comparingLong(OrderSummary::totalUnits);
          default -> throw new IllegalArgumentException("Invalid summary sort");
        };
    if (sort.endsWith(" DESC")) {
      primary = primary.reversed();
    }
    return primary.thenComparing(summary -> summary.id().toString());
  }
}
