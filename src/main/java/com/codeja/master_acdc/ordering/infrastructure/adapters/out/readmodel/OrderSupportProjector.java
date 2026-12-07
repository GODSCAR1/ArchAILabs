package com.codeja.master_acdc.ordering.infrastructure.adapters.out.readmodel;

import static org.springframework.data.mongodb.core.query.Criteria.where;
import static org.springframework.data.mongodb.core.query.Query.query;

import com.codeja.master_acdc.ordering.application.port.OrderSupportProjectionEvent;
import com.codeja.master_acdc.ordering.application.port.ProjectOrderSupport;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.data.mongodb.core.MongoTemplate;
import org.springframework.data.mongodb.core.query.Criteria;
import org.springframework.data.mongodb.core.query.Update;

/** Historial aditivo y progreso monótono por versión de SAGA, independiente del estado de Order. */
public final class OrderSupportProjector implements ProjectOrderSupport {
  private static final Logger LOG = LoggerFactory.getLogger(OrderSupportProjector.class);
  private final MongoTemplate mongo;
  private final String collection;

  public OrderSupportProjector(MongoTemplate mongo, String collection) {
    this.mongo = mongo;
    this.collection = collection;
  }

  @Override
  public void project(OrderSupportProjectionEvent event) {
    UUID orderId = event.header().orderId();
    ensureSkeleton(orderId);
    mongo.updateFirst(
        query(where("_id").is(orderId)),
        new Update().addToSet("eventHistory", OrderSupportMongoMapper.history(event)),
        OrderDetailDocument.class,
        collection);
    event.rejection().ifPresent(rejection -> projectRejection(event, rejection));
    event.checkout().ifPresent(progress -> projectCheckout(orderId, progress));
  }

  private void projectCheckout(UUID orderId, OrderSupportProjectionEvent.Progress progress) {
    var newer =
        new Criteria()
            .orOperator(
                where("checkout").exists(false),
                where("checkout.sagaVersion").lt(progress.sagaVersion()),
                where("checkout.sagaVersion")
                    .is(progress.sagaVersion())
                    .and("checkout.stepIndex")
                    .lt(progress.stepIndex()));
    mongo.updateFirst(
        query(where("_id").is(orderId).andOperator(newer)),
        new Update().set("checkout", OrderSupportMongoMapper.checkout(progress)),
        OrderDetailDocument.class,
        collection);
  }

  private void projectRejection(
      OrderSupportProjectionEvent event, OrderSupportProjectionEvent.Rejection rejection) {
    int version = event.header().aggregateVersion();
    var newer =
        new Criteria()
            .orOperator(
                where("rejection").exists(false), where("rejection.aggregateVersion").lt(version));
    var document = OrderSupportMongoMapper.rejection(rejection).append("aggregateVersion", version);
    mongo.updateFirst(
        query(where("_id").is(event.header().orderId()).andOperator(newer)),
        new Update().set("rejection", document),
        OrderDetailDocument.class,
        collection);
  }

  private void ensureSkeleton(UUID orderId) {
    try {
      mongo.upsert(
          query(where("_id").is(orderId)),
          new Update().setOnInsert("version", 0).setOnInsert("snapshotComplete", false),
          OrderDetailDocument.class,
          collection);
    } catch (DuplicateKeyException concurrentInsert) {
      LOG.debug("Concurrent support skeleton creation; completing pending projection steps");
    }
  }
}
