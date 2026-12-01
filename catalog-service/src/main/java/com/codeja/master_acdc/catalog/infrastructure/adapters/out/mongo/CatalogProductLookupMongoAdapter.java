package com.codeja.master_acdc.catalog.infrastructure.adapters.out.mongo;

import com.codeja.master_acdc.catalog.domain.model.CatalogProductSummary;
import com.codeja.master_acdc.catalog.domain.port.CatalogProductLookup;
import java.util.List;
import java.util.UUID;
import org.springframework.data.mongodb.core.MongoTemplate;
import org.springframework.data.mongodb.core.query.Criteria;
import org.springframework.data.mongodb.core.query.Query;

public final class CatalogProductLookupMongoAdapter implements CatalogProductLookup {
  private final MongoTemplate mongo;

  public CatalogProductLookupMongoAdapter(MongoTemplate mongo) {
    this.mongo = mongo;
  }

  @Override
  public List<CatalogProductSummary> findByIds(List<UUID> ids) {
    if (ids.isEmpty()) {
      return List.of();
    }
    Query query = Query.query(Criteria.where("_id").in(ids));
    query.fields().include("_id").include("sku").include("name");
    return mongo
        .query(CatalogProduct.class)
        .as(CatalogProductSummaryMongoView.class)
        .matching(query)
        .all()
        .stream()
        .map(CatalogProductSummaryMongoMapper::toDomain)
        .toList();
  }
}
