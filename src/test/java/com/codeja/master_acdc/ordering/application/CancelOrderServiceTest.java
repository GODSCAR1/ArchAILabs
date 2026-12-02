package com.codeja.master_acdc.ordering.application;

import static com.codeja.master_acdc.ordering.OrderFixtures.CLOCK;
import static com.codeja.master_acdc.ordering.OrderFixtures.NOW;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.BDDMockito.given;
import static org.mockito.BDDMockito.then;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;

import com.codeja.master_acdc.ordering.application.port.CancelOrderCommand;
import com.codeja.master_acdc.ordering.domain.event.OrderCancelled;
import com.codeja.master_acdc.ordering.domain.exception.OrderNotCancellableException;
import com.codeja.master_acdc.ordering.domain.exception.OrderNotFoundException;
import com.codeja.master_acdc.ordering.domain.model.Order;
import com.codeja.master_acdc.ordering.domain.model.OrderLine;
import com.codeja.master_acdc.ordering.domain.model.OrderStatus;
import com.codeja.master_acdc.ordering.domain.port.OrderRepository;
import com.codeja.master_acdc.ordering.domain.port.PublishOrderEvents;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.junit.jupiter.api.Test;

class CancelOrderServiceTest {

  private static final UUID ORDER_ID = UUID.fromString("550e8400-e29b-41d4-a716-446655440000");
  private static final UUID CUSTOMER_ID = UUID.fromString("660e8400-e29b-41d4-a716-446655440000");
  private static final UUID A = UUID.fromString("11111111-1111-1111-1111-111111111111");

  private final OrderRepository orderRepository = mock(OrderRepository.class);
  private final PublishOrderEvents publisher = mock(PublishOrderEvents.class);
  private final CancelOrderService service =
      new CancelOrderService(orderRepository, publisher, CLOCK);

  @Test
  void should_cancel_and_publish_when_order_pending() {
    Order pending =
        Order.restore(ORDER_ID, CUSTOMER_ID, OrderStatus.PENDING, List.of(new OrderLine(A, 3)), 1);
    given(orderRepository.findByIdAndCustomerId(ORDER_ID, CUSTOMER_ID))
        .willReturn(Optional.of(pending));
    given(orderRepository.cancelIfCancelable(ORDER_ID, CUSTOMER_ID, 2)).willReturn(true);

    var result = service.cancel(new CancelOrderCommand(ORDER_ID, CUSTOMER_ID));

    assertThat(result.status()).isEqualTo(OrderStatus.CANCELLED);
    then(publisher)
        .should()
        .publish(
            List.of(new OrderCancelled(ORDER_ID, pending.lines(), 2, NOW, OrderStatus.PENDING)));
  }

  @Test
  void should_report_not_found_when_order_absent_or_foreign() {
    given(orderRepository.findByIdAndCustomerId(ORDER_ID, CUSTOMER_ID))
        .willReturn(Optional.empty());

    assertThatThrownBy(() -> service.cancel(new CancelOrderCommand(ORDER_ID, CUSTOMER_ID)))
        .isInstanceOf(OrderNotFoundException.class);
    then(publisher).should(never()).publish(any());
    then(orderRepository).should(never()).cancelIfCancelable(any(), any(), anyInt());
  }

  @Test
  void should_report_not_cancellable_when_order_shipped() {
    Order shipped =
        Order.restore(ORDER_ID, CUSTOMER_ID, OrderStatus.SHIPPED, List.of(new OrderLine(A, 3)), 1);
    given(orderRepository.findByIdAndCustomerId(ORDER_ID, CUSTOMER_ID))
        .willReturn(Optional.of(shipped));

    assertThatThrownBy(() -> service.cancel(new CancelOrderCommand(ORDER_ID, CUSTOMER_ID)))
        .isInstanceOf(OrderNotCancellableException.class);
    then(publisher).should(never()).publish(any());
    then(orderRepository).should(never()).cancelIfCancelable(any(), any(), anyInt());
  }

  @Test
  void should_report_not_cancellable_when_update_matches_no_row() {
    Order pending =
        Order.restore(ORDER_ID, CUSTOMER_ID, OrderStatus.PENDING, List.of(new OrderLine(A, 3)), 1);
    given(orderRepository.findByIdAndCustomerId(ORDER_ID, CUSTOMER_ID))
        .willReturn(Optional.of(pending));
    given(orderRepository.cancelIfCancelable(ORDER_ID, CUSTOMER_ID, 2)).willReturn(false);

    assertThatThrownBy(() -> service.cancel(new CancelOrderCommand(ORDER_ID, CUSTOMER_ID)))
        .isInstanceOf(OrderNotCancellableException.class);
    then(publisher).should(never()).publish(any());
  }

  @Test
  void should_not_publish_when_order_not_found() {
    given(orderRepository.findByIdAndCustomerId(ORDER_ID, CUSTOMER_ID))
        .willReturn(Optional.empty());

    assertThatThrownBy(() -> service.cancel(new CancelOrderCommand(ORDER_ID, CUSTOMER_ID)))
        .isInstanceOf(OrderNotFoundException.class);
    then(publisher).shouldHaveNoInteractions();
  }
}
