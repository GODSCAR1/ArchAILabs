package com.codeja.master_acdc.ordering.infrastructure.adapters.out.readmodel;

import com.codeja.master_acdc.ordering.application.port.OrderDetailWithNames;
import com.codeja.master_acdc.ordering.application.port.OrderDetailsQuery;
import com.codeja.master_acdc.ordering.domain.model.OrderReadScope;
import java.util.Optional;
import java.util.UUID;
import org.springframework.data.mongodb.core.MongoTemplate;
import org.springframework.data.mongodb.core.query.Criteria;
import org.springframework.data.mongodb.core.query.Query;

public final class MongoOrderDetails implements OrderDetailsQuery {
  private final MongoTemplate mongo;
  private final String collection;

  public MongoOrderDetails(MongoTemplate mongo, String collection) {
    this.mongo = mongo;
    this.collection = collection;
  }

  @Override
  public Optional<OrderDetailWithNames> findVisibleById(UUID id, OrderReadScope scope) {
    if (scope == OrderReadScope.None.INSTANCE) {
      return Optional.empty();
    }
    var criteria = Criteria.where("_id").is(id).and("snapshotComplete").is(true);
    if (scope instanceof OrderReadScope.Own own) {
      criteria.and("customerId").is(own.customerId());
    }
    return Optional.ofNullable(
            mongo.findOne(Query.query(criteria), OrderDetailDocument.class, collection))
        .map(OrderReadModelMongoMapper::detail);
  }

  @Override
  public Optional<UUID> findOwner(UUID id) {
    var query = Query.query(Criteria.where("_id").is(id));
    query.fields().include("customerId").exclude("_id");
    return Optional.ofNullable(mongo.findOne(query, OrderOwnerDocument.class, collection))
        .map(OrderOwnerDocument::customerId);
  }
}
