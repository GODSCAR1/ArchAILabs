package com.codeja.master_acdc.ordering.infrastructure.adapters.out.catalog;

import com.codeja.master_acdc.ordering.domain.exception.CatalogCallFailedException;
import com.codeja.master_acdc.ordering.domain.exception.CatalogUnavailableException;
import com.codeja.master_acdc.ordering.domain.exception.PaymentPriceUnavailableException;
import com.codeja.master_acdc.ordering.domain.model.OrderLine;
import com.codeja.master_acdc.ordering.domain.port.OrderAmountCalculator;
import com.codeja.master_acdc.pricing.domain.model.OrderPricing;
import com.codeja.master_acdc.pricing.domain.model.PricingLine;
import com.codeja.master_acdc.pricing.domain.model.PricingOrder;
import java.math.BigDecimal;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.stream.Collectors;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.web.client.RestClientException;
import org.springframework.web.client.RestClientResponseException;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.json.JsonMapper;

public final class CatalogOrderAmountCalculator implements OrderAmountCalculator {
  private static final Logger LOG = LoggerFactory.getLogger(CatalogOrderAmountCalculator.class);
  private static final JsonMapper JSON = JsonMapper.builder().build();
  private static final String PRODUCT_NOT_FOUND =
      "https://api.master-acdc.dev/problems/product-not-found";
  private final CatalogClient catalog;
  private final OrderPricing pricing;

  public CatalogOrderAmountCalculator(CatalogClient catalog, OrderPricing pricing) {
    this.catalog = catalog;
    this.pricing = pricing;
  }

  @Override
  public BigDecimal calculate(List<OrderLine> lines) {
    List<UUID> ids = lines.stream().map(OrderLine::productId).distinct().toList();
    Map<UUID, CatalogClient.ProductPrice> prices;
    try {
      prices =
          catalog.prices(ids).stream()
              .collect(Collectors.toMap(CatalogClient.ProductPrice::id, p -> p));
    } catch (RestClientResponseException ex) {
      if (ex.getStatusCode().is4xxClientError()) {
        if (ex.getStatusCode().value() == 404 && isProductNotFound(ex)) {
          throw new PaymentPriceUnavailableException(ex);
        }
        LOG.error("Catalog prices request failed: HTTP {}", ex.getStatusCode().value());
        throw new CatalogCallFailedException(ex);
      }
      throw new CatalogUnavailableException(ex);
    } catch (RestClientException ex) {
      throw new CatalogUnavailableException(ex);
    }
    List<PricingLine> pricingLines =
        lines.stream().map(line -> toPricingLine(line, prices)).toList();
    return pricing.subtotal(new PricingOrder(pricingLines));
  }

  private static boolean isProductNotFound(RestClientResponseException exception) {
    try {
      return PRODUCT_NOT_FOUND.equals(
          JSON.readTree(exception.getResponseBodyAsByteArray()).path("type").asText(""));
    } catch (JacksonException failure) {
      return false;
    }
  }

  private PricingLine toPricingLine(OrderLine line, Map<UUID, CatalogClient.ProductPrice> prices) {
    CatalogClient.ProductPrice price = prices.get(line.productId());
    if (price == null) {
      throw new PaymentPriceUnavailableException();
    }
    return new PricingLine(price.sku(), line.quantity(), BigDecimal.valueOf(price.amount()));
  }
}
