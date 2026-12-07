package com.codeja.master_acdc.ordering.infrastructure.adapters.out.readmodel;

import com.codeja.master_acdc.ordering.application.port.OrderSupportDetail;
import com.codeja.master_acdc.ordering.application.port.OrderSupportQuery;
import java.util.Optional;
import java.util.UUID;
import org.bson.Document;
import org.springframework.data.mongodb.core.MongoTemplate;

/** Consulta la vista de detalle; sin respaldo SQL ni lecturas de escritura. */
public final class MongoOrderSupport implements OrderSupportQuery {
  private final MongoTemplate mongo;
  private final String collection;

  public MongoOrderSupport(MongoTemplate mongo, String collection) {
    this.mongo = mongo;
    this.collection = collection;
  }

  @Override
  public Optional<OrderSupportDetail> findById(UUID id) {
    if (id == null) {
      return Optional.empty();
    }
    return Optional.ofNullable(mongo.findById(id, Document.class, collection))
        .map(OrderSupportViewMongoMapper::detail);
  }
}
