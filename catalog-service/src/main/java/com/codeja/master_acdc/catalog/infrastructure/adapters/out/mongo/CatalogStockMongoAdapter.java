package com.codeja.master_acdc.catalog.infrastructure.adapters.out.mongo;

import com.codeja.master_acdc.catalog.domain.model.StockLevel;
import com.codeja.master_acdc.catalog.domain.port.ProjectStock;
import java.util.ArrayList;
import java.util.List;
import org.springframework.data.mongodb.core.FindAndModifyOptions;
import org.springframework.data.mongodb.core.MongoTemplate;
import org.springframework.data.mongodb.core.query.Criteria;
import org.springframework.data.mongodb.core.query.Query;
import org.springframework.data.mongodb.core.query.Update;

/**
 * Proyecta el saldo con una sola operación atómica por evento. Solo actualiza si la versión
 * recibida es mayor que la guardada; un producto desconocido, un duplicado o un valor viejo no
 * crean documento ni invalidan la caché (ADR 0020).
 */
public final class CatalogStockMongoAdapter implements ProjectStock {
  private final MongoTemplate mongo;

  public CatalogStockMongoAdapter(MongoTemplate mongo) {
    this.mongo = mongo;
  }

  @Override
  public List<String> update(List<StockLevel> levels) {
    List<String> changed = new ArrayList<>();
    for (StockLevel level : levels) {
      CatalogProduct previous = apply(level);
      if (previous != null && previous.availableStock() != level.available()) {
        changed.add(previous.sku());
      }
    }
    return List.copyOf(changed);
  }

  private CatalogProduct apply(StockLevel level) {
    Criteria versionIsOlderOrMissing =
        new Criteria()
            .orOperator(
                Criteria.where("stockVersion").lt(level.stockVersion()),
                Criteria.where("stockVersion").exists(false));
    Query query =
        Query.query(
            new Criteria()
                .andOperator(Criteria.where("_id").is(level.productId()), versionIsOlderOrMissing));
    Update update =
        new Update()
            .set("availableStock", level.available())
            .set("stockVersion", level.stockVersion());
    return mongo.findAndModify(
        query, update, FindAndModifyOptions.options().returnNew(false), CatalogProduct.class);
  }
}
