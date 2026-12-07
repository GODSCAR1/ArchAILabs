package com.codeja.master_acdc.ordering.infrastructure.adapters.in.web;

import com.codeja.master_acdc.ordering.application.port.OrderSupportDetail;

final class OrderSupportWebMapper {
  private OrderSupportWebMapper() {}

  static OrderSupportResponse response(OrderSupportDetail detail) {
    return new OrderSupportResponse(
        detail.id(),
        detail.status(),
        detail.history().stream().map(OrderSupportWebMapper::entry).toList(),
        detail.saga().map(OrderSupportWebMapper::saga).orElse(null));
  }

  static OrderSupportResponse.HistoryEntry entry(OrderSupportDetail.Entry entry) {
    boolean legacy = entry.legacyStatus() != null;
    return new OrderSupportResponse.HistoryEntry(
        entry.eventId(),
        entry.type(),
        entry.occurredAt(),
        legacy ? Boolean.TRUE : null,
        entry.legacyStatus(),
        entry.checkout().map(OrderSupportWebMapper::checkout).orElse(null),
        entry
            .rejection()
            .map(rejection -> new OrderSupportResponse.Rejection(rejection.reason()))
            .orElse(null));
  }

  static OrderSupportResponse.Checkout checkout(OrderSupportDetail.Checkout checkout) {
    return new OrderSupportResponse.Checkout(
        checkout.sagaId(),
        checkout.sagaVersion(),
        checkout.stepIndex(),
        checkout.step(),
        checkout.state(),
        checkout.retries(),
        checkout.reason().orElse(null),
        checkout.compensationStep().orElse(null),
        checkout.deadline().orElse(null));
  }

  static OrderSupportResponse.Saga saga(OrderSupportDetail.Saga saga) {
    return new OrderSupportResponse.Saga(
        saga.sagaId(),
        saga.sagaVersion(),
        saga.state(),
        saga.retries(),
        saga.reason().orElse(null),
        saga.compensationStep().orElse(null),
        saga.deadline().orElse(null));
  }
}
