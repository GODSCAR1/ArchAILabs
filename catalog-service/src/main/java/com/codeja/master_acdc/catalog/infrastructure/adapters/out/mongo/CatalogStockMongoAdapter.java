package com.codeja.master_acdc.catalog.infrastructure.adapters.out.mongo;

import com.codeja.master_acdc.catalog.domain.model.StockLevel;
import com.codeja.master_acdc.catalog.domain.port.ProjectStock;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.stream.Collectors;
import org.springframework.data.mongodb.core.BulkOperations;
import org.springframework.data.mongodb.core.MongoTemplate;
import org.springframework.data.mongodb.core.query.Criteria;
import org.springframework.data.mongodb.core.query.Query;
import org.springframework.data.mongodb.core.query.Update;

public final class CatalogStockMongoAdapter implements ProjectStock {
  private final MongoTemplate mongo;

  public CatalogStockMongoAdapter(MongoTemplate mongo) {
    this.mongo = mongo;
  }

  @Override
  public List<String> update(List<StockLevel> levels) {
    if (levels.isEmpty()) {
      return List.of();
    }
    Map<UUID, Integer> available =
        levels.stream()
            .collect(Collectors.toMap(StockLevel::productId, StockLevel::available, (a, b) -> b));
    Query query = Query.query(Criteria.where("_id").in(available.keySet()));
    query.fields().include("_id").include("sku").include("availableStock");
    var products =
        mongo.query(CatalogProduct.class).as(CatalogProductIdView.class).matching(query).all();
    if (products.isEmpty()) {
      return List.of();
    }
    BulkOperations bulk = mongo.bulkOps(BulkOperations.BulkMode.UNORDERED, CatalogProduct.class);
    List<String> skus = new ArrayList<>();
    for (var product : products) {
      int next = available.getOrDefault(product.id(), product.availableStock());
      if (next == product.availableStock()) {
        continue;
      }
      bulk.updateOne(
          Query.query(Criteria.where("_id").is(product.id())),
          new Update().set("availableStock", next));
      skus.add(product.sku());
    }
    if (!skus.isEmpty()) {
      bulk.execute();
    }
    return List.copyOf(skus);
  }
}
