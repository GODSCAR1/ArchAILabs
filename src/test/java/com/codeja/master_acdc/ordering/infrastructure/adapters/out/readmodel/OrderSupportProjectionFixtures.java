package com.codeja.master_acdc.ordering.infrastructure.adapters.out.readmodel;

import com.codeja.master_acdc.ordering.application.port.OrderSupportProjectionEvent;
import java.time.Instant;
import java.util.Optional;
import java.util.UUID;

final class OrderSupportProjectionFixtures {
  static final Instant AT = Instant.parse("2026-12-07T10:15:30Z");
  static final UUID SAGA = UUID.fromString("713be12a-bf25-40d8-9297-309c3f670932");

  private OrderSupportProjectionFixtures() {}

  static OrderSupportProjectionEvent progress(UUID order, int version, int index, String state) {
    var snapshot = snapshot(state);
    String step =
        switch (state) {
          case "COMPENSATION_STUCK" -> "COMPENSATION_STUCK";
          case "REFUNDING_PAYMENT" -> "REFUND_STARTED";
          case "RELEASING_STOCK" -> "RELEASE_STARTED";
          case "FAILED" -> "STOCK_RELEASED";
          default -> "PAYMENT_CAPTURED";
        };
    return new OrderSupportProjectionEvent(
        new OrderSupportProjectionEvent.Header(
            UUID.randomUUID(), "OrderCheckoutProgressed", order, 1, AT.minusSeconds(version)),
        Optional.of(new OrderSupportProjectionEvent.Progress(SAGA, version, index, step, snapshot)),
        Optional.empty());
  }

  static OrderSupportProjectionEvent rejection(UUID order, int version, String reason) {
    return new OrderSupportProjectionEvent(
        new OrderSupportProjectionEvent.Header(
            UUID.randomUUID(), "OrderRejected", order, version, AT),
        Optional.empty(),
        Optional.of(new OrderSupportProjectionEvent.Rejection(SAGA, reason)));
  }

  private static OrderSupportProjectionEvent.Snapshot snapshot(String state) {
    return switch (state) {
      case "COMPENSATION_STUCK" ->
          new OrderSupportProjectionEvent.Snapshot(
              state,
              3,
              Optional.of("PAYMENT_TIMEOUT"),
              Optional.of("REFUND_PAYMENT"),
              Optional.empty());
      case "REFUNDING_PAYMENT" ->
          new OrderSupportProjectionEvent.Snapshot(
              state,
              0,
              Optional.of("PAYMENT_TIMEOUT"),
              Optional.of("REFUND_PAYMENT"),
              Optional.of(AT.plusSeconds(30)));
      case "RELEASING_STOCK" ->
          new OrderSupportProjectionEvent.Snapshot(
              state,
              0,
              Optional.of("PAYMENT_TIMEOUT"),
              Optional.of("RELEASE_STOCK"),
              Optional.of(AT.plusSeconds(10)));
      case "FAILED" ->
          new OrderSupportProjectionEvent.Snapshot(
              state, 0, Optional.of("PAYMENT_TIMEOUT"), Optional.empty(), Optional.empty());
      default ->
          new OrderSupportProjectionEvent.Snapshot(
              state, 0, Optional.empty(), Optional.empty(), Optional.empty());
    };
  }
}
