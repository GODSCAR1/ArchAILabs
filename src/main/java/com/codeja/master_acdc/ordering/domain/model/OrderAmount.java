package com.codeja.master_acdc.ordering.domain.model;

import com.codeja.master_acdc.ordering.domain.exception.InvalidOrderException;
import java.math.BigDecimal;

/**
 * Importe de un pedido y procedencia: {@code pricesFromCache} indica que sale del último precio
 * conocido porque Catálogo no respondió.
 */
public record OrderAmount(BigDecimal total, boolean pricesFromCache) {

  public OrderAmount {
    if (total == null || total.signum() < 0) {
      throw new InvalidOrderException("order amount must not be negative");
    }
  }
}
