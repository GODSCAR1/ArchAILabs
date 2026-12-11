package com.codeja.master_acdc.ordering.domain.port;

import com.codeja.master_acdc.ordering.domain.model.OrderAmount;
import com.codeja.master_acdc.ordering.domain.model.OrderLine;
import java.util.List;

/** Calcula el importe de un pedido con los precios actuales o el último precio conocido. */
public interface OrderAmountCalculator {
  OrderAmount calculate(List<OrderLine> lines);
}
