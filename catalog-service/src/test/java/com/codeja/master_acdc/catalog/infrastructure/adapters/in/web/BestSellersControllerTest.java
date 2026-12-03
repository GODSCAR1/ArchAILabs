package com.codeja.master_acdc.catalog.infrastructure.adapters.in.web;

import static org.mockito.BDDMockito.given;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.codeja.master_acdc.catalog.application.port.FindBestSellersUseCase;
import com.codeja.master_acdc.catalog.domain.exception.InvalidLimitException;
import com.codeja.master_acdc.catalog.domain.model.ProductSales;
import com.codeja.master_acdc.catalog.infrastructure.config.CatalogSecurityConfiguration;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.webmvc.test.autoconfigure.WebMvcTest;
import org.springframework.context.annotation.Import;
import org.springframework.http.MediaType;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;

@WebMvcTest(BestSellersController.class)
@Import(CatalogSecurityConfiguration.class)
class BestSellersControllerTest {
  private static final Instant OCCURRED_AT = Instant.parse("2026-12-03T10:15:30Z");
  private static final UUID FIRST_PRODUCT = UUID.fromString("a1b2c3d4-e5f6-4a7b-8c9d-0e1f2a3b4c5d");

  @Autowired MockMvc mockMvc;

  @MockitoBean FindBestSellersUseCase findBestSellersUseCase;

  @Test
  @DisplayName("Más vendidos devuelve el ranking")
  void should_return_ranking_when_best_sellers_are_requested() throws Exception {
    given(findBestSellersUseCase.bestSellers(10))
        .willReturn(
            List.of(
                new ProductSales(FIRST_PRODUCT, 7, 2, OCCURRED_AT),
                new ProductSales(UUID.randomUUID(), 3, 0, OCCURRED_AT)));

    mockMvc
        .perform(get("/api/products/best-sellers"))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$[0].productId").value(FIRST_PRODUCT.toString()))
        .andExpect(jsonPath("$[0].unitsSold").value(7))
        .andExpect(jsonPath("$[0].reserved").value(2))
        .andExpect(jsonPath("$[0].lastOrderAt").exists())
        .andExpect(jsonPath("$[1].unitsSold").value(3));
  }

  @Test
  @DisplayName("Límite inválido se rechaza")
  void should_return_bad_request_when_limit_is_invalid() throws Exception {
    given(findBestSellersUseCase.bestSellers(0)).willThrow(new InvalidLimitException());

    mockMvc
        .perform(get("/api/products/best-sellers").queryParam("limit", "0"))
        .andExpect(status().isBadRequest())
        .andExpect(content().contentTypeCompatibleWith(MediaType.APPLICATION_PROBLEM_JSON))
        .andExpect(jsonPath("$.type").value("https://api.master-acdc.dev/problems/invalid-limit"));
  }
}
