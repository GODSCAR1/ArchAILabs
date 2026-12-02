package com.codeja.master_acdc.ordering.infrastructure.adapters.out.readmodel;

import static org.springframework.data.mongodb.core.query.Criteria.where;
import static org.springframework.data.mongodb.core.query.Query.query;

import com.codeja.master_acdc.ordering.application.port.OrderProjectionEvent;
import com.codeja.master_acdc.ordering.application.port.ProjectOrderDetail;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.data.mongodb.core.MongoTemplate;
import org.springframework.data.mongodb.core.query.Update;

public final class OrderDetailProjector implements ProjectOrderDetail {
  private static final Logger LOG = LoggerFactory.getLogger(OrderDetailProjector.class);
  private final MongoTemplate mongo;
  private final String collection;

  public OrderDetailProjector(MongoTemplate mongo, String collection) {
    this.mongo = mongo;
    this.collection = collection;
  }

  @Override
  public void project(OrderProjectionEvent event) {
    ensureSkeleton(event);
    event
        .snapshot()
        .ifPresent(
            snapshot ->
                mongo.updateFirst(
                    query(
                        where("_id")
                            .is(event.header().orderId())
                            .and("snapshotComplete")
                            .is(false)),
                    OrderProjectionMongoMapper.detailSnapshot(snapshot),
                    OrderDetailDocument.class,
                    collection));
    mongo.updateFirst(
        query(where("_id").is(event.header().orderId())),
        new Update().addToSet("history", OrderProjectionMongoMapper.history(event)),
        OrderDetailDocument.class,
        collection);
    var current = query(where("_id").is(event.header().orderId()));
    current.addCriteria(where("version").lt(event.header().aggregateVersion()));
    mongo.updateFirst(
        current,
        new Update()
            .set("status", event.status())
            .set("version", event.header().aggregateVersion()),
        OrderDetailDocument.class,
        collection);
  }

  private void ensureSkeleton(OrderProjectionEvent event) {
    try {
      mongo.upsert(
          query(where("_id").is(event.header().orderId())),
          new Update().setOnInsert("version", 0).setOnInsert("snapshotComplete", false),
          OrderDetailDocument.class,
          collection);
    } catch (DuplicateKeyException concurrentInsert) {
      LOG.debug("Concurrent detail skeleton creation; completing pending projection steps");
    }
  }
}
