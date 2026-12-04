package com.codeja.master_acdc.catalog.application;

import com.codeja.master_acdc.catalog.application.port.FindBestSellersUseCase;
import com.codeja.master_acdc.catalog.domain.exception.InvalidLimitException;
import com.codeja.master_acdc.catalog.domain.model.ProductSales;
import com.codeja.master_acdc.catalog.domain.port.BestSellersRepository;
import java.util.List;

public final class FindBestSellersService implements FindBestSellersUseCase {
  private static final int MIN_LIMIT = 1;
  private static final int MAX_LIMIT = 100;

  private final BestSellersRepository repository;

  public FindBestSellersService(BestSellersRepository repository) {
    this.repository = repository;
  }

  @Override
  public List<ProductSales> bestSellers(int limit) {
    if (limit < MIN_LIMIT || limit > MAX_LIMIT) {
      throw new InvalidLimitException();
    }
    return repository.findTop(limit);
  }
}
