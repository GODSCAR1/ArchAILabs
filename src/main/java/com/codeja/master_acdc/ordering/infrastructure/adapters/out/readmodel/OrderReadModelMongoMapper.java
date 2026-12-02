package com.codeja.master_acdc.ordering.infrastructure.adapters.out.readmodel;

import com.codeja.master_acdc.ordering.application.port.OrderDetailWithNames;
import com.codeja.master_acdc.ordering.domain.model.OrderSummary;

final class OrderReadModelMongoMapper {
  private OrderReadModelMongoMapper() {}

  static OrderSummary summary(OrderSummaryDocument document) {
    return new OrderSummary(
        document.id(),
        document.customerName(),
        Math.toIntExact(document.lineCount()),
        Math.toIntExact(document.totalUnits()));
  }

  static OrderDetailWithNames detail(OrderDetailDocument document) {
    var lines =
        document.lines().stream()
            .map(
                line ->
                    new OrderDetailWithNames.Line(
                        line.productId(), line.quantity(), line.productName()))
            .toList();
    return new OrderDetailWithNames(
        document.id(),
        document.status(),
        lines,
        document.version(),
        !document.imported() && lines.stream().allMatch(line -> line.productName() != null));
  }
}
