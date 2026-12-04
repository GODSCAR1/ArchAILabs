package com.codeja.master_acdc.catalog.infrastructure.adapters.out.mongo;

import com.codeja.master_acdc.catalog.domain.model.ProductSales;
import com.codeja.master_acdc.catalog.domain.port.BestSellersRepository;
import java.util.List;
import org.springframework.data.domain.Sort;
import org.springframework.data.mongodb.core.MongoTemplate;
import org.springframework.data.mongodb.core.query.Criteria;
import org.springframework.data.mongodb.core.query.Query;

/** Ranking de más vendidos leído de la vista de ventas, ordenado por unidades vendidas. */
public final class BestSellersMongoAdapter implements BestSellersRepository {
  private final MongoTemplate mongo;

  public BestSellersMongoAdapter(MongoTemplate mongo) {
    this.mongo = mongo;
  }

  @Override
  public List<ProductSales> findTop(int limit) {
    Query query =
        new Query(Criteria.where("unitsSold").gte(0))
            .with(Sort.by(Sort.Direction.DESC, "unitsSold"))
            .limit(limit);
    return mongo.find(query, ProductSalesDocument.class).stream()
        .map(
            document ->
                new ProductSales(
                    document.productId(),
                    document.unitsSold(),
                    document.reserved(),
                    document.lastOrderAt()))
        .toList();
  }
}
