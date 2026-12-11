package com.codeja.master_acdc.ordering.application.port;

import com.codeja.master_acdc.ordering.domain.model.OrderCreation;
import com.codeja.master_acdc.ordering.domain.model.OrderLine;
import java.math.BigDecimal;
import java.util.Currency;
import java.util.List;
import java.util.UUID;

public record PreparedOrder(
    UUID customerId,
    List<OrderLine> lines,
    OrderCreation creation,
    BigDecimal total,
    Currency currency,
    boolean pricesFromCache) {
  public PreparedOrder {
    lines = List.copyOf(lines);
  }
}
