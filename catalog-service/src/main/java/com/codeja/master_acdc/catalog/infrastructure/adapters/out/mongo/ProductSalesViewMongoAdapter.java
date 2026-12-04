package com.codeja.master_acdc.catalog.infrastructure.adapters.out.mongo;

import com.codeja.master_acdc.catalog.domain.port.ProductSalesView;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.data.mongodb.core.MongoTemplate;
import org.springframework.data.mongodb.core.query.Criteria;
import org.springframework.data.mongodb.core.query.Query;
import org.springframework.data.mongodb.core.query.Update;

/**
 * Proyección idempotente en dos pasos: asegura el documento y aplica el efecto solo si el evento no
 * está registrado. Cada actualización por producto es atómica.
 */
public final class ProductSalesViewMongoAdapter implements ProductSalesView {
  private final MongoTemplate mongo;

  public ProductSalesViewMongoAdapter(MongoTemplate mongo) {
    this.mongo = mongo;
  }

  @Override
  public void recordReservation(UUID productId, int quantity, UUID eventId, Instant occurredAt) {
    apply(productId, eventId, occurredAt, 0L, quantity);
  }

  @Override
  public void recordSale(UUID productId, int quantity, UUID eventId, Instant occurredAt) {
    apply(productId, eventId, occurredAt, quantity, -quantity);
  }

  @Override
  public void releaseReservation(UUID productId, int quantity, UUID eventId, Instant occurredAt) {
    apply(productId, eventId, occurredAt, 0L, -quantity);
  }

  @Override
  public void revertSale(UUID productId, int quantity, UUID eventId, Instant occurredAt) {
    apply(productId, eventId, occurredAt, -quantity, 0L);
  }

  private void apply(
      UUID productId, UUID eventId, Instant occurredAt, long soldDelta, long reservedDelta) {
    ensureDocument(productId, occurredAt);
    Update effect =
        new Update()
            .inc("unitsSold", soldDelta)
            .inc("reserved", reservedDelta)
            .max("lastOrderAt", occurredAt)
            .addToSet("appliedEvents", eventId);
    Query filter = Query.query(Criteria.where("_id").is(productId));
    excludeAppliedEvent(filter, eventId);
    mongo.updateFirst(filter, effect, ProductSalesDocument.class);
  }

  private void excludeAppliedEvent(Query filter, UUID eventId) {
    filter.addCriteria(Criteria.where("appliedEvents").ne(eventId));
  }

  private void ensureDocument(UUID productId, Instant occurredAt) {
    Update creation =
        new Update()
            .setOnInsert("unitsSold", 0L)
            .setOnInsert("reserved", 0L)
            .setOnInsert("lastOrderAt", occurredAt)
            .setOnInsert("appliedEvents", List.of());
    try {
      mongo.upsert(
          Query.query(Criteria.where("_id").is(productId)), creation, ProductSalesDocument.class);
    } catch (DuplicateKeyException concurrentCreation) {
      // Otro hilo creó el documento entre la consulta y el upsert: ya existe, seguimos con el
      // efecto.
    }
  }
}
