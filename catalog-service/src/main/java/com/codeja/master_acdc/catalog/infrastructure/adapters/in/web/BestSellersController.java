package com.codeja.master_acdc.catalog.infrastructure.adapters.in.web;

import com.codeja.master_acdc.catalog.application.port.FindBestSellersUseCase;
import io.swagger.v3.oas.annotations.Parameter;
import java.util.List;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

@RestController
class BestSellersController {
  private final FindBestSellersUseCase findBestSellersUseCase;

  public BestSellersController(FindBestSellersUseCase findBestSellersUseCase) {
    this.findBestSellersUseCase = findBestSellersUseCase;
  }

  @GetMapping(value = "/api/products/best-sellers", produces = "application/json")
  public List<BestSellerResponse> bestSellers(
      @Parameter(description = "Número de productos del ranking") @RequestParam(defaultValue = "10")
          int limit) {
    return BestSellerWebMapper.toResponse(findBestSellersUseCase.bestSellers(limit));
  }
}
