package com.codeja.master_acdc.ordering.infrastructure.adapters.out.catalog;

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
import org.springframework.web.client.RestClientException;

public final class CatalogOrderAmountCalculator implements OrderAmountCalculator {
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
    } catch (RestClientException ex) {
      throw new CatalogUnavailableException(ex);
    }
    List<PricingLine> pricingLines =
        lines.stream().map(line -> toPricingLine(line, prices)).toList();
    return pricing.subtotal(new PricingOrder(pricingLines));
  }

  private PricingLine toPricingLine(OrderLine line, Map<UUID, CatalogClient.ProductPrice> prices) {
    CatalogClient.ProductPrice price = prices.get(line.productId());
    if (price == null) {
      throw new PaymentPriceUnavailableException();
    }
    return new PricingLine(price.sku(), line.quantity(), BigDecimal.valueOf(price.amount()));
  }
}
