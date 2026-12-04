package com.codeja.master_acdc.catalog.domain.port;

import com.codeja.master_acdc.catalog.domain.model.ProductSales;
import java.util.List;

/** Lecturas de la vista de ventas. */
public interface BestSellersRepository {

  List<ProductSales> findTop(int limit);
}
