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
import static org.mockito.Mockito.verifyNoInteractions;

import com.codeja.master_acdc.ordering.application.port.CancelOrderCommand;
import com.codeja.master_acdc.ordering.domain.checkout.CheckoutData;
import com.codeja.master_acdc.ordering.domain.checkout.CheckoutPolicy;
import com.codeja.master_acdc.ordering.domain.checkout.CheckoutSaga;
import com.codeja.master_acdc.ordering.domain.checkout.StoredCheckoutSaga;
import com.codeja.master_acdc.ordering.domain.event.OrderCancelled;
import com.codeja.master_acdc.ordering.domain.exception.OrderNotCancellableException;
import com.codeja.master_acdc.ordering.domain.exception.OrderNotFoundException;
import com.codeja.master_acdc.ordering.domain.model.Order;
import com.codeja.master_acdc.ordering.domain.model.OrderLine;
import com.codeja.master_acdc.ordering.domain.model.OrderStatus;
import com.codeja.master_acdc.ordering.domain.port.CheckoutSagaStore;
import com.codeja.master_acdc.ordering.domain.port.OrderRepository;
import com.codeja.master_acdc.ordering.domain.port.PublishOrderEvents;
import java.math.BigDecimal;
import java.time.Duration;
import java.util.Currency;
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
  private final CheckoutSagaStore checkout = mock(CheckoutSagaStore.class);
  private final CancelOrderService service =
      new CancelOrderService(orderRepository, publisher, CLOCK, checkout);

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
    verifyNoInteractions(checkout);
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
    verifyNoInteractions(checkout);
  }

  @Test
  void should_reject_without_writes_when_pending_order_has_checkout() {
    Order pending =
        Order.restore(ORDER_ID, CUSTOMER_ID, OrderStatus.PENDING, List.of(new OrderLine(A, 3)), 1);
    given(orderRepository.findByIdAndCustomerId(ORDER_ID, CUSTOMER_ID))
        .willReturn(Optional.of(pending));
    var saga =
        CheckoutSaga.place(
            new CheckoutData(
                ORDER_ID, ORDER_ID, pending.lines(), BigDecimal.TEN, Currency.getInstance("COP")),
            new CheckoutPolicy(
                Duration.ofSeconds(10),
                Duration.ofSeconds(30),
                Duration.ofSeconds(30),
                Duration.ofSeconds(10),
                Duration.ofSeconds(30)),
            NOW);
    given(checkout.loadByOrderId(ORDER_ID))
        .willReturn(Optional.of(new StoredCheckoutSaga(saga, 1, NOW)));
    var before = saga.snapshot();

    assertThatThrownBy(() -> service.cancel(new CancelOrderCommand(ORDER_ID, CUSTOMER_ID)))
        .isInstanceOf(OrderNotCancellableException.class);
    assertThat(pending.status()).isEqualTo(OrderStatus.PENDING);
    assertThat(pending.version()).isEqualTo(1);
    assertThat(pending.pullEvents()).isEmpty();
    assertThat(saga.snapshot()).isEqualTo(before);
    then(orderRepository).should(never()).cancelIfCancelable(any(), any(), anyInt());
    verifyNoInteractions(publisher);
  }

  @Test
  void should_fail_closed_when_checkout_storage_is_unavailable() {
    Order pending =
        Order.restore(ORDER_ID, CUSTOMER_ID, OrderStatus.PENDING, List.of(new OrderLine(A, 3)), 1);
    given(orderRepository.findByIdAndCustomerId(ORDER_ID, CUSTOMER_ID))
        .willReturn(Optional.of(pending));
    given(checkout.loadByOrderId(ORDER_ID))
        .willThrow(new IllegalStateException("storage unavailable"));

    assertThatThrownBy(() -> service.cancel(new CancelOrderCommand(ORDER_ID, CUSTOMER_ID)))
        .isInstanceOf(IllegalStateException.class)
        .hasMessage("storage unavailable");
    assertThat(pending.status()).isEqualTo(OrderStatus.PENDING);
    assertThat(pending.version()).isEqualTo(1);
    then(orderRepository).should(never()).cancelIfCancelable(any(), any(), anyInt());
    verifyNoInteractions(publisher);
  }
}
