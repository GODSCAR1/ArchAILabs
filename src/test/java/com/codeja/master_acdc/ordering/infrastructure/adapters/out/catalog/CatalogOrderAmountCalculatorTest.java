package com.codeja.master_acdc.ordering.infrastructure.adapters.out.catalog;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.codeja.master_acdc.ordering.domain.exception.CatalogUnavailableException;
import com.codeja.master_acdc.ordering.domain.exception.PaymentPriceUnavailableException;
import com.codeja.master_acdc.ordering.domain.model.OrderAmount;
import com.codeja.master_acdc.ordering.domain.model.OrderLine;
import com.codeja.master_acdc.ordering.infrastructure.adapters.out.catalog.CatalogClient.ProductPrice;
import com.codeja.master_acdc.pricing.domain.model.OrderPricing;
import com.github.benmanes.caffeine.cache.Cache;
import com.github.benmanes.caffeine.cache.Caffeine;
import io.github.resilience4j.circuitbreaker.CallNotPermittedException;
import io.github.resilience4j.circuitbreaker.CircuitBreaker;
import io.github.resilience4j.circuitbreaker.CircuitBreakerConfig;
import io.github.resilience4j.circuitbreaker.CircuitBreakerRegistry;
import java.math.BigDecimal;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

class CatalogOrderAmountCalculatorTest {
  private static final Instant NOW = Instant.parse("2026-12-10T10:00:00Z");
  private static final Clock CLOCK = Clock.fixed(NOW, ZoneOffset.UTC);
  private static final Duration OPEN_WAIT = Duration.ofSeconds(7);

  @Test
  @DisplayName("El importe usa los precios actuales y el descuento por volumen")
  void should_calculate_discounted_subtotal_when_prices_exist() {
    UUID id = UUID.randomUUID();
    var calculator = calculator(ids -> List.of(new ProductPrice(id, "SKU", 100)), CLOCK, cache());

    OrderAmount amount = calculator.calculate(List.of(new OrderLine(id, 10)));

    assertThat(amount.total()).isEqualByComparingTo("900.00");
    assertThat(amount.pricesFromCache()).isFalse();
  }

  @Test
  @DisplayName("Un producto sin precio impide calcular el importe")
  void should_reject_calculation_when_price_is_missing() {
    var calculator = calculator(ids -> List.of(), CLOCK, cache());

    assertThatThrownBy(() -> calculator.calculate(List.of(new OrderLine(UUID.randomUUID(), 1))))
        .isInstanceOf(PaymentPriceUnavailableException.class);
  }

  @Test
  @DisplayName("El fallback usa el último precio conocido de todas las líneas")
  void should_calculate_with_cached_prices_when_catalog_is_unavailable() {
    UUID id = UUID.randomUUID();
    var cache = cache();
    calculator(ids -> List.of(new ProductPrice(id, "SKU", 100)), CLOCK, cache)
        .calculate(List.of(new OrderLine(id, 10)));

    OrderAmount amount = cachedFallback(cache, CLOCK, List.of(new OrderLine(id, 10)));

    assertThat(amount.total()).isEqualByComparingTo("900.00");
    assertThat(amount.pricesFromCache()).isTrue();
  }

  @Test
  @DisplayName("Sin precio conocido de una línea no se mezcla: el pedido no se crea")
  void should_reject_fallback_when_a_line_has_no_cached_price() {
    UUID known = UUID.randomUUID();
    UUID unknown = UUID.randomUUID();
    var cache = cache();
    calculator(ids -> List.of(new ProductPrice(known, "SKU", 100)), CLOCK, cache)
        .calculate(List.of(new OrderLine(known, 1)));

    assertThatThrownBy(
            () ->
                cachedFallback(
                    cache, CLOCK, List.of(new OrderLine(known, 1), new OrderLine(unknown, 1))))
        .isInstanceOf(CatalogUnavailableException.class);
  }

  @Test
  @DisplayName("Crear pedido con catálogo caído y precio en cache caducado")
  void should_reject_fallback_when_the_cached_price_is_expired() {
    UUID id = UUID.randomUUID();
    var cache = cache();
    calculator(ids -> List.of(new ProductPrice(id, "SKU", 100)), CLOCK, cache)
        .calculate(List.of(new OrderLine(id, 1)));
    Clock fifteenMinutesLater = Clock.fixed(NOW.plus(Duration.ofMinutes(15)), ZoneOffset.UTC);

    assertThatThrownBy(
            () -> cachedFallback(cache, fifteenMinutesLater, List.of(new OrderLine(id, 1))))
        .isInstanceOf(CatalogUnavailableException.class)
        .extracting(failure -> ((CatalogUnavailableException) failure).retryAfterSeconds())
        .isEqualTo(1);
  }

  @Test
  @DisplayName("El circuito abierto informa cuánto le queda antes de reintentar")
  void should_report_open_wait_when_circuit_rejects_the_call() {
    UUID id = UUID.randomUUID();
    var cache = cache();
    calculator(ids -> List.of(new ProductPrice(id, "SKU", 100)), CLOCK, cache)
        .calculate(List.of(new OrderLine(id, 1)));
    CallNotPermittedException rejected =
        CallNotPermittedException.createCallNotPermittedException(
            CircuitBreaker.of("catalog", openConfig()));

    assertThat(openFallback(cache, List.of(new OrderLine(id, 1)), rejected).pricesFromCache())
        .isTrue();
    assertThatThrownBy(
            () -> openFallback(cache, List.of(new OrderLine(UUID.randomUUID(), 1)), rejected))
        .isInstanceOf(CatalogUnavailableException.class)
        .extracting(failure -> ((CatalogUnavailableException) failure).retryAfterSeconds())
        .isEqualTo((int) OPEN_WAIT.toSeconds());
  }

  private static OrderAmount cachedFallback(
      Cache<UUID, CatalogOrderAmountCalculator.CachedPrice> cache,
      Clock clock,
      List<OrderLine> lines) {
    return calculator(ids -> List.of(), clock, cache)
        .fromCache(lines, new CatalogUnavailableException(new IllegalStateException()));
  }

  private static OrderAmount openFallback(
      Cache<UUID, CatalogOrderAmountCalculator.CachedPrice> cache,
      List<OrderLine> lines,
      CallNotPermittedException rejected) {
    return calculator(ids -> List.of(), CLOCK, cache).fromCache(lines, rejected);
  }

  private static CatalogOrderAmountCalculator calculator(
      CatalogClient client,
      Clock clock,
      Cache<UUID, CatalogOrderAmountCalculator.CachedPrice> cache) {
    return new CatalogOrderAmountCalculator(
        client,
        new OrderPricing(clock, BigDecimal.ZERO),
        clock,
        cache,
        CircuitBreakerRegistry.of(openConfig()));
  }

  private static Cache<UUID, CatalogOrderAmountCalculator.CachedPrice> cache() {
    return Caffeine.newBuilder().build();
  }

  private static CircuitBreakerConfig openConfig() {
    return CircuitBreakerConfig.custom().waitDurationInOpenState(OPEN_WAIT).build();
  }
}
