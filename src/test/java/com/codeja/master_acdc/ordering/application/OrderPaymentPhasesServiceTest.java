package com.codeja.master_acdc.ordering.application;

import static com.codeja.master_acdc.ordering.OrderFixtures.CLOCK;
import static com.codeja.master_acdc.ordering.OrderFixtures.NOW;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import com.codeja.master_acdc.ordering.application.port.ConfirmOrderCommand;
import com.codeja.master_acdc.ordering.domain.event.OrderConfirmed;
import com.codeja.master_acdc.ordering.domain.event.OrderPaymentAbandoned;
import com.codeja.master_acdc.ordering.domain.event.OrderPaymentStarted;
import com.codeja.master_acdc.ordering.domain.exception.OrderNotConfirmableException;
import com.codeja.master_acdc.ordering.domain.exception.PaymentPriceUnavailableException;
import com.codeja.master_acdc.ordering.domain.model.Order;
import com.codeja.master_acdc.ordering.domain.model.OrderConfirmation;
import com.codeja.master_acdc.ordering.domain.model.OrderLine;
import com.codeja.master_acdc.ordering.domain.model.OrderStatus;
import com.codeja.master_acdc.ordering.domain.model.PaymentAttempt;
import com.codeja.master_acdc.ordering.domain.port.OrderPayments;
import com.codeja.master_acdc.ordering.domain.port.OrderRepository;
import com.codeja.master_acdc.ordering.domain.port.PublishOrderEvents;
import java.math.BigDecimal;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

class OrderPaymentPhasesServiceTest {
  private static final BigDecimal FIXED_AMOUNT = new BigDecimal("25.30");
  private final UUID id = UUID.randomUUID();
  private final UUID customer = UUID.randomUUID();
  private final UUID product = UUID.randomUUID();
  private final ConfirmOrderCommand command = new ConfirmOrderCommand(id, customer);
  private final OrderRepository orders = mock(OrderRepository.class);
  private final OrderPayments payments = mock(OrderPayments.class);
  private final PublishOrderEvents events = mock(PublishOrderEvents.class);
  private final OrderPaymentPhasesService service =
      new OrderPaymentPhasesService(orders, payments, events, CLOCK);

  @Test
  void should_persist_and_publish_start_when_pending_order_is_loaded() {
    Order order = givenOrder(OrderStatus.PENDING);
    var attempt = new PaymentAttempt(BigDecimal.TEN, 0);
    when(payments.startAttempt(order, BigDecimal.TEN)).thenReturn(attempt);
    assertThat(service.start(command, BigDecimal.TEN)).isEqualTo(attempt);
    assertThat(order.status()).isEqualTo(OrderStatus.PAYING);
    assertThat(order.version()).isEqualTo(8);
    verify(events).publish(List.of(new OrderPaymentStarted(id, 8, NOW)));
  }

  @ParameterizedTest
  @ValueSource(booleans = {false, true})
  void should_persist_and_publish_abandonment_when_payment_is_paying(boolean declined) {
    Order order = givenOrder(OrderStatus.PAYING);
    service.abandon(command, declined);
    assertThat(order.status()).isEqualTo(OrderStatus.PENDING);
    assertThat(order.version()).isEqualTo(8);
    verify(payments).abandonAttempt(order, declined);
    verify(events).publish(List.of(new OrderPaymentAbandoned(id, 8, NOW)));
  }

  @Test
  void should_return_final_version_when_payment_is_settled() {
    Order order = givenOrder(OrderStatus.PAYING);
    when(payments.fixedAmount(id, customer)).thenReturn(Optional.of(FIXED_AMOUNT));
    var result = service.settle(command);
    assertThat(result.status()).isEqualTo(OrderStatus.PAID);
    assertThat(result.version()).isEqualTo(8);
    assertThat(result.lines()).containsExactly(new OrderLine(product, 2));
    verify(payments).settle(order);
    verify(events)
        .publish(
            List.of(
                new OrderConfirmed(
                    id,
                    List.of(new OrderLine(product, 2)),
                    8,
                    NOW,
                    new OrderConfirmation(FIXED_AMOUNT, OrderStatus.PAYING))));
  }

  @Test
  @DisplayName("Confirmación conserva el importe fijado")
  void should_publish_stored_amount_when_payment_is_settled_after_price_change() {
    givenOrder(OrderStatus.PAYING);
    when(payments.fixedAmount(id, customer)).thenReturn(Optional.of(FIXED_AMOUNT));
    service.settle(command);
    verify(events)
        .publish(
            List.of(
                new OrderConfirmed(
                    id,
                    List.of(new OrderLine(product, 2)),
                    8,
                    NOW,
                    new OrderConfirmation(FIXED_AMOUNT, OrderStatus.PAYING))));
  }

  @Test
  void should_reject_settlement_before_mutating_order_when_fixed_amount_is_missing() {
    Order order = givenOrder(OrderStatus.PAYING);
    when(payments.fixedAmount(id, customer)).thenReturn(Optional.empty());
    assertThatThrownBy(() -> service.settle(command))
        .isInstanceOf(PaymentPriceUnavailableException.class);
    assertThat(order.status()).isEqualTo(OrderStatus.PAYING);
    assertThat(order.version()).isEqualTo(7);
    assertThat(order.pullEvents()).isEmpty();
    verifyNoInteractions(events);
    verify(payments, org.mockito.Mockito.never()).settle(any());
  }

  @Test
  void should_not_publish_when_conditional_write_loses() {
    givenOrder(OrderStatus.PAYING);
    when(payments.fixedAmount(id, customer)).thenReturn(Optional.of(FIXED_AMOUNT));
    doThrow(new OrderNotConfirmableException(id)).when(payments).settle(any());
    assertThatThrownBy(() -> service.settle(command))
        .isInstanceOf(OrderNotConfirmableException.class);
    verifyNoInteractions(events);
  }

  @Test
  void should_reject_every_phase_when_order_is_missing_or_foreign() {
    assertThatThrownBy(() -> service.start(command, BigDecimal.TEN))
        .isInstanceOf(OrderNotConfirmableException.class);
    assertThatThrownBy(() -> service.abandon(command, false))
        .isInstanceOf(OrderNotConfirmableException.class);
    assertThatThrownBy(() -> service.settle(command))
        .isInstanceOf(OrderNotConfirmableException.class);
    verifyNoInteractions(payments, events);
  }

  private Order givenOrder(OrderStatus status) {
    Order order = Order.restore(id, customer, status, List.of(new OrderLine(product, 2)), 7);
    when(orders.findByIdAndCustomerId(id, customer)).thenReturn(Optional.of(order));
    return order;
  }
}
