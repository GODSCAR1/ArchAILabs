package com.codeja.master_acdc.catalog.infrastructure.adapters.in.web;

import com.codeja.master_acdc.catalog.domain.model.ProductSales;
import java.util.List;

final class BestSellerWebMapper {

  private BestSellerWebMapper() {}

  public static List<BestSellerResponse> toResponse(List<ProductSales> sales) {
    return sales.stream().map(BestSellerWebMapper::toResponse).toList();
  }

  private static BestSellerResponse toResponse(ProductSales sales) {
    return new BestSellerResponse(
        sales.productId(), sales.unitsSold(), sales.reserved(), sales.lastOrderAt());
  }
}
