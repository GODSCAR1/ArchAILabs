package com.codeja.master_acdc.ordering.infrastructure.adapters.out.catalog;

import com.codeja.master_acdc.ordering.domain.exception.CatalogCallFailedException;
import com.codeja.master_acdc.ordering.domain.exception.CatalogUnavailableException;
import com.codeja.master_acdc.ordering.domain.exception.PaymentPriceUnavailableException;
import com.codeja.master_acdc.ordering.domain.model.OrderAmount;
import com.codeja.master_acdc.ordering.domain.model.OrderLine;
import com.codeja.master_acdc.ordering.domain.port.OrderAmountCalculator;
import com.codeja.master_acdc.pricing.domain.model.OrderPricing;
import com.codeja.master_acdc.pricing.domain.model.PricingLine;
import com.codeja.master_acdc.pricing.domain.model.PricingOrder;
import com.github.benmanes.caffeine.cache.Cache;
import io.github.resilience4j.circuitbreaker.CallNotPermittedException;
import io.github.resilience4j.circuitbreaker.CircuitBreakerRegistry;
import io.github.resilience4j.circuitbreaker.annotation.CircuitBreaker;
import java.math.BigDecimal;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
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

public class CatalogOrderAmountCalculator implements OrderAmountCalculator {
  private static final Logger LOG = LoggerFactory.getLogger(CatalogOrderAmountCalculator.class);
  private static final JsonMapper JSON = JsonMapper.builder().build();
  private static final String PRODUCT_NOT_FOUND =
      "https://api.master-acdc.dev/problems/product-not-found";
  private static final String CIRCUIT = "catalog";
  private static final Duration MAX_PRICE_AGE = Duration.ofMinutes(15);
  private static final int DEFAULT_RETRY_AFTER_SECONDS = 1;
  private final CatalogClient catalog;
  private final OrderPricing pricing;
  private final Clock clock;
  private final Cache<UUID, CachedPrice> lastPrices;
  private final CircuitBreakerRegistry breakers;

  public CatalogOrderAmountCalculator(
      CatalogClient catalog,
      OrderPricing pricing,
      Clock clock,
      Cache<UUID, CachedPrice> lastPrices,
      CircuitBreakerRegistry breakers) {
    this.catalog = catalog;
    this.pricing = pricing;
    this.clock = clock;
    this.lastPrices = lastPrices;
    this.breakers = breakers;
  }

  @Override
  @CircuitBreaker(name = CIRCUIT, fallbackMethod = "fromCache")
  public OrderAmount calculate(List<OrderLine> lines) {
    var prices = pricesById(lines);
    List<PricingLine> pricingLines =
        lines.stream().map(line -> toPricingLine(line, prices)).toList();
    remember(prices);
    return new OrderAmount(totalOf(pricingLines), false);
  }

  /** Catálogo no respondió: vale el último precio conocido de todas las líneas o no hay pedido. */
  OrderAmount fromCache(List<OrderLine> lines, CatalogUnavailableException failure) {
    return cachedAmount(lines, DEFAULT_RETRY_AFTER_SECONDS);
  }

  /** Circuito abierto: el fallback no espera timeouts y anuncia cuánto queda por esperar. */
  OrderAmount fromCache(List<OrderLine> lines, CallNotPermittedException rejection) {
    return cachedAmount(lines, openRetryAfterSeconds());
  }

  private Map<UUID, CatalogClient.ProductPrice> pricesById(List<OrderLine> lines) {
    List<UUID> ids = lines.stream().map(OrderLine::productId).distinct().toList();
    try {
      return catalog.prices(ids).stream()
          .collect(Collectors.toMap(CatalogClient.ProductPrice::id, price -> price));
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
  }

  private void remember(Map<UUID, CatalogClient.ProductPrice> prices) {
    Instant now = clock.instant();
    prices.forEach(
        (id, price) -> lastPrices.put(id, new CachedPrice(price.sku(), price.amount(), now)));
  }

  private OrderAmount cachedAmount(List<OrderLine> lines, int retryAfterSeconds) {
    Instant now = clock.instant();
    List<PricingLine> cached = new ArrayList<>();
    for (OrderLine line : lines) {
      CachedPrice price = lastPrices.getIfPresent(line.productId());
      if (price == null || !price.isUsableAt(now)) {
        throw new CatalogUnavailableException(retryAfterSeconds);
      }
      cached.add(new PricingLine(price.sku(), line.quantity(), BigDecimal.valueOf(price.amount())));
    }
    return new OrderAmount(totalOf(cached), true);
  }

  private int openRetryAfterSeconds() {
    long waitMillis =
        breakers
            .getConfiguration(CIRCUIT)
            .orElseGet(breakers::getDefaultConfig)
            .getWaitIntervalFunctionInOpenState()
            .apply(1);
    // Nunca 0: "reintenta ya" contra un circuito recién abierto solo añade presión.
    return Math.max(1, (int) Math.ceil(waitMillis / 1000.0));
  }

  private BigDecimal totalOf(List<PricingLine> lines) {
    return pricing.subtotal(new PricingOrder(lines));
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

  /** Último precio conocido de un producto; {@code acquiredAt} decide si aún vale. */
  public record CachedPrice(String sku, long amount, Instant acquiredAt) {
    boolean isUsableAt(Instant now) {
      return acquiredAt.plus(MAX_PRICE_AGE).isAfter(now);
    }
  }
}
