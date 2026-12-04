package com.codeja.master_acdc.catalog.application.port;

import com.codeja.master_acdc.catalog.domain.model.ProductSales;
import java.util.List;

/** Consulta de más vendidos leída únicamente desde la vista de ventas. */
public interface FindBestSellersUseCase {

  List<ProductSales> bestSellers(int limit);
}
