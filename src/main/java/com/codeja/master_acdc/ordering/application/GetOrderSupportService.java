package com.codeja.master_acdc.ordering.application;

import com.codeja.master_acdc.ordering.application.port.GetOrderSupportUseCase;
import com.codeja.master_acdc.ordering.application.port.OrderSupportDetail;
import com.codeja.master_acdc.ordering.application.port.OrderSupportQuery;
import com.codeja.master_acdc.ordering.domain.exception.OrderNotFoundException;
import java.util.Comparator;
import java.util.UUID;

/** Lee una vista completa y la ordena para presentación; no consulta datos de escritura. */
public final class GetOrderSupportService implements GetOrderSupportUseCase {
  private static final Comparator<OrderSupportDetail.Entry> ORDER =
      Comparator.comparingInt(OrderSupportDetail.Entry::aggregateVersion)
          .thenComparing(entry -> entry.progress() ? 1 : 0)
          .thenComparingInt(OrderSupportDetail.Entry::sagaVersion)
          .thenComparingInt(OrderSupportDetail.Entry::stepIndex)
          .thenComparing(OrderSupportDetail.Entry::occurredAt)
          .thenComparing(OrderSupportDetail.Entry::sequence);

  private final OrderSupportQuery views;

  public GetOrderSupportService(OrderSupportQuery views) {
    this.views = views;
  }

  @Override
  public OrderSupportDetail get(UUID id) {
    OrderSupportDetail detail =
        views.findById(id).orElseThrow(() -> new OrderNotFoundException(id));
    if (!detail.snapshotComplete()) {
      throw new OrderProjectionPendingException();
    }
    return new OrderSupportDetail(
        detail.id(),
        detail.status(),
        true,
        detail.history().stream().sorted(ORDER).toList(),
        detail.saga());
  }
}
