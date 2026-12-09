package com.codeja.master_acdc.ordering.application;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.codeja.master_acdc.ordering.application.port.OrderSupportDetail;
import com.codeja.master_acdc.ordering.application.port.OrderSupportQuery;
import com.codeja.master_acdc.ordering.domain.exception.OrderNotFoundException;
import com.codeja.master_acdc.ordering.domain.model.OrderStatus;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.junit.jupiter.api.Test;

class GetOrderSupportServiceTest {
  private static final Instant AT = Instant.parse("2026-12-07T10:15:30Z");

  @Test
  void should_reject_when_view_is_absent() {
    var service = new GetOrderSupportService(id -> Optional.empty());
    assertThatThrownBy(() -> service.get(UUID.randomUUID()))
        .isInstanceOf(OrderNotFoundException.class);
    assertThatThrownBy(() -> service.get(null)).isInstanceOf(OrderNotFoundException.class);
  }

  @Test
  void should_request_retry_when_skeleton_is_incomplete() {
    UUID id = UUID.randomUUID();
    var service = new GetOrderSupportService(query(detail(id, false, List.of(), Optional.empty())));
    assertThatThrownBy(() -> service.get(id)).isInstanceOf(OrderProjectionPendingException.class);
  }

  @Test
  void should_order_lifecycle_before_progress_when_history_is_mixed() {
    UUID id = UUID.randomUUID();
    var saga =
        new OrderSupportDetail.Saga(
            UUID.randomUUID(),
            2,
            "COMPLETED",
            0,
            Optional.empty(),
            Optional.empty(),
            Optional.empty());
    var service = new GetOrderSupportService(query(mixedDetail(id, saga)));

    var result = service.get(id);

    assertThat(result.history())
        .extracting(OrderSupportDetail.Entry::type)
        .containsExactly(null, "OrderPlaced", "OrderCheckoutProgressed", "OrderConfirmed");
    assertThat(result.history().getFirst().legacyStatus()).isEqualTo("PENDING");
    assertThat(result.saga()).contains(saga);
    assertThat(result.snapshotComplete()).isTrue();
  }

  private static OrderSupportDetail mixedDetail(UUID id, OrderSupportDetail.Saga saga) {
    return detail(
        id,
        true,
        List.of(completedEntry(), progressEntry(), placedEntry(), legacyEntry()),
        Optional.of(saga));
  }

  private static OrderSupportDetail.Entry legacyEntry() {
    return new OrderSupportDetail.Entry(
        null,
        null,
        AT.minusSeconds(30),
        0,
        0,
        0,
        false,
        5,
        Optional.empty(),
        Optional.empty(),
        "PENDING");
  }

  private static OrderSupportDetail.Entry placedEntry() {
    return new OrderSupportDetail.Entry(
        UUID.randomUUID(),
        "OrderPlaced",
        AT,
        1,
        0,
        0,
        false,
        0,
        Optional.empty(),
        Optional.empty(),
        null);
  }

  private static OrderSupportDetail.Entry progressEntry() {
    return new OrderSupportDetail.Entry(
        UUID.randomUUID(),
        "OrderCheckoutProgressed",
        AT,
        1,
        2,
        0,
        true,
        1,
        Optional.empty(),
        Optional.empty(),
        null);
  }

  private static OrderSupportDetail.Entry completedEntry() {
    return new OrderSupportDetail.Entry(
        UUID.randomUUID(),
        "OrderConfirmed",
        AT.plusSeconds(5),
        2,
        0,
        0,
        false,
        2,
        Optional.empty(),
        Optional.empty(),
        null);
  }

  private static OrderSupportQuery query(OrderSupportDetail detail) {
    return id -> Optional.of(detail);
  }

  private static OrderSupportDetail detail(
      UUID id,
      boolean complete,
      List<OrderSupportDetail.Entry> history,
      Optional<OrderSupportDetail.Saga> saga) {
    return new OrderSupportDetail(id, OrderStatus.PENDING, complete, history, saga);
  }
}
