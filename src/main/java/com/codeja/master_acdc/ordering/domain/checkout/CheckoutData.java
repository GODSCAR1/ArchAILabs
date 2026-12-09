package com.codeja.master_acdc.ordering.domain.checkout;

import com.codeja.master_acdc.ordering.domain.exception.InvalidCheckoutException;
import com.codeja.master_acdc.ordering.domain.model.OrderLine;
import java.math.BigDecimal;
import java.util.Currency;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.UUID;

/** Datos inmutables con los que arranca una compra. */
public record CheckoutData(
    UUID sagaId, UUID orderId, List<OrderLine> lines, BigDecimal total, Currency currency) {

  public CheckoutData {
    if (sagaId == null) {
      throw new InvalidCheckoutException("saga id is required");
    }
    if (orderId == null) {
      throw new InvalidCheckoutException("order id is required");
    }
    requireLines(lines);
    if (total == null || total.signum() < 0) {
      throw new InvalidCheckoutException("total must not be negative");
    }
    if (currency == null) {
      throw new InvalidCheckoutException("currency is required");
    }
    lines = List.copyOf(lines);
  }

  private static void requireLines(List<OrderLine> lines) {
    if (lines == null || lines.isEmpty()) {
      throw new InvalidCheckoutException("checkout lines are required");
    }
    Set<UUID> products = new HashSet<>();
    for (OrderLine line : lines) {
      if (line == null) {
        throw new InvalidCheckoutException("checkout line is required");
      }
      if (!products.add(line.productId())) {
        throw new InvalidCheckoutException("duplicate product " + line.productId());
      }
    }
  }
}
