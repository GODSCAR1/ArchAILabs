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
        new OrderDetailWithNames.Metadata(
            document.version(),
            !document.imported() && lines.stream().allMatch(line -> line.productName() != null),
            rejectionReason(document)));
  }

  private static java.util.Optional<String> rejectionReason(OrderDetailDocument document) {
    var rejection = document.rejection();
    if (document.status() != com.codeja.master_acdc.ordering.domain.model.OrderStatus.REJECTED
        || rejection == null
        || rejection.aggregateVersion() != document.version()) {
      return java.util.Optional.empty();
    }
    return java.util.Optional.ofNullable(rejection.reason());
  }
}
