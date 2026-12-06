package com.codeja.master_acdc.ordering.domain.model;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.codeja.master_acdc.ordering.domain.checkout.CheckoutFailureReason;
import com.codeja.master_acdc.ordering.domain.checkout.OrderRejection;
import com.codeja.master_acdc.ordering.domain.event.OrderCancelled;
import com.codeja.master_acdc.ordering.domain.event.OrderConfirmed;
import com.codeja.master_acdc.ordering.domain.event.OrderPaymentAbandoned;
import com.codeja.master_acdc.ordering.domain.event.OrderPaymentStarted;
import com.codeja.master_acdc.ordering.domain.event.OrderPlaced;
import com.codeja.master_acdc.ordering.domain.event.OrderRefunded;
import com.codeja.master_acdc.ordering.domain.event.OrderRejected;
import com.codeja.master_acdc.ordering.domain.exception.DuplicateProductException;
import com.codeja.master_acdc.ordering.domain.exception.EmptyOrderException;
import com.codeja.master_acdc.ordering.domain.exception.InvalidOrderException;
import com.codeja.master_acdc.ordering.domain.exception.InvalidQuantityException;
import com.codeja.master_acdc.ordering.domain.exception.OrderNotCancellableException;
import com.codeja.master_acdc.ordering.domain.exception.OrderNotConfirmableException;
import com.codeja.master_acdc.ordering.domain.exception.OrderNotRefundableException;
import com.codeja.master_acdc.ordering.domain.exception.OrderNotRejectableException;
import java.math.BigDecimal;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;

class OrderTest {
  private static final Clock CLOCK =
      Clock.fixed(Instant.parse("2026-12-01T10:00:00Z"), ZoneOffset.UTC);
  private static final Instant NOW = CLOCK.instant();
  private static final BigDecimal AMOUNT = new BigDecimal("25.30");
  private static final OrderCreation CREATION = new OrderCreation(null, Map.of(), NOW);

  @ParameterizedTest
  @EnumSource(
      value = OrderStatus.class,
      names = {"PAID", "SHIPPED"})
  void should_refund_preserving_order_data_when_status_is_refundable(OrderStatus status) {
    Order order =
        Order.restore(UUID.randomUUID(), CUSTOMER, status, List.of(new OrderLine(A, 3)), 7);
    order.refund(NOW);
    assertThat(order.customerId()).isEqualTo(CUSTOMER);
    assertThat(order.lines()).containsExactly(new OrderLine(A, 3));
    assertThat(order.status()).isEqualTo(OrderStatus.REFUNDED);
    assertThat(order.version()).isEqualTo(8);
    assertThat(order.pullEvents())
        .containsExactly(new OrderRefunded(order.id(), order.lines(), 8, NOW, status));
  }

  @ParameterizedTest
  @EnumSource(
      value = OrderStatus.class,
      names = {"PENDING", "PAYING", "CANCELLED", "REFUNDED"})
  void should_reject_refund_when_status_is_not_refundable(OrderStatus status) {
    Order order =
        Order.restore(UUID.randomUUID(), CUSTOMER, status, List.of(new OrderLine(A, 3)), 7);
    assertThatThrownBy(() -> order.refund(NOW)).isInstanceOf(OrderNotRefundableException.class);
    assertThat(order.version()).isEqualTo(7);
    assertThat(order.pullEvents()).isEmpty();
  }

  @Test
  void should_reject_cancellation_when_status_is_refunded() {
    Order order =
        Order.restore(
            UUID.randomUUID(), CUSTOMER, OrderStatus.REFUNDED, List.of(new OrderLine(A, 3)), 1);
    assertThatThrownBy(() -> order.cancel(NOW)).isInstanceOf(OrderNotCancellableException.class);
  }

  @Test
  @DisplayName("Cancelación mientras el pago está en curso")
  void should_reject_cancellation_when_status_is_paying() {
    Order order =
        Order.restore(
            UUID.randomUUID(), CUSTOMER, OrderStatus.PAYING, List.of(new OrderLine(A, 3)), 1);
    assertThatThrownBy(() -> order.cancel(NOW)).isInstanceOf(OrderNotCancellableException.class);
  }

  private static final UUID CUSTOMER = UUID.fromString("550e8400-e29b-41d4-a716-446655440000");
  private static final UUID A = UUID.fromString("11111111-1111-1111-1111-111111111111");
  private static final UUID B = UUID.fromString("22222222-2222-2222-2222-222222222222");
  private static final UUID SAGA = UUID.fromString("33333333-3333-3333-3333-333333333333");

  @Test
  void should_create_pending_order_when_lines_valid() {
    Order order =
        Order.place(CUSTOMER, List.of(new OrderLine(A, 3), new OrderLine(B, 2)), CREATION);

    assertThat(order.id()).isNotNull();
    assertThat(order.customerId()).isEqualTo(CUSTOMER);
    assertThat(order.status()).isEqualTo(OrderStatus.PENDING);
    assertThat(order.lines()).containsExactly(new OrderLine(A, 3), new OrderLine(B, 2));
    assertThat(order.version()).isEqualTo(1);
    assertThat(order.pullEvents())
        .containsExactly(new OrderPlaced(order.id(), CUSTOMER, 1, CREATION, order.lines()));
  }

  @Test
  void should_reject_order_when_line_quantity_not_positive() {
    assertThatThrownBy(() -> Order.place(CUSTOMER, List.of(new OrderLine(A, 0)), CREATION))
        .isInstanceOf(InvalidQuantityException.class);
    assertThatThrownBy(() -> Order.place(CUSTOMER, List.of(new OrderLine(A, -1)), CREATION))
        .isInstanceOf(InvalidQuantityException.class);
  }

  @Test
  void should_reject_order_when_no_lines() {
    assertThatThrownBy(() -> Order.place(CUSTOMER, List.of(), CREATION))
        .isInstanceOf(EmptyOrderException.class);
    assertThatThrownBy(() -> Order.place(CUSTOMER, null, CREATION))
        .isInstanceOf(EmptyOrderException.class);
  }

  @Test
  @DisplayName("Un pedido requiere cliente")
  void should_reject_order_when_customer_is_null() {
    assertThatThrownBy(() -> Order.place(null, List.of(new OrderLine(A, 1)), CREATION))
        .isInstanceOf(InvalidOrderException.class);
  }

  @Test
  @DisplayName("Las líneas del pedido no pueden alterarse desde fuera")
  void should_keep_lines_immutable_when_input_is_modified() {
    var lines = new ArrayList<>(List.of(new OrderLine(A, 3)));
    Order order = Order.place(CUSTOMER, lines, CREATION);
    lines.clear();
    assertThat(order.lines()).containsExactly(new OrderLine(A, 3));
    assertThatThrownBy(() -> order.lines().clear())
        .isInstanceOf(UnsupportedOperationException.class);
  }

  @Test
  @DisplayName("La identidad de un pedido es su id")
  void should_compare_identity_when_other_data_differs() {
    UUID id = UUID.randomUUID();
    Order first = Order.restore(id, CUSTOMER, OrderStatus.PENDING, List.of(new OrderLine(A, 3)), 1);
    Order second = Order.restore(id, UUID.randomUUID(), OrderStatus.PAID, List.of(), 2);
    assertThat(first).isEqualTo(second).hasSameHashCodeAs(second);
    assertThat(first).isNotEqualTo(Order.place(CUSTOMER, List.of(new OrderLine(A, 3)), CREATION));
  }

  @Test
  @DisplayName("Confirmar un pedido pendiente inicia el pago")
  void should_start_payment_when_order_is_pending() {
    Order order = Order.place(CUSTOMER, List.of(new OrderLine(A, 3)), CREATION);
    order.pullEvents();
    order.confirm(NOW);
    assertThat(order.status()).isEqualTo(OrderStatus.PAYING);
    assertThat(order.version()).isEqualTo(2);
    assertThat(order.pullEvents()).containsExactly(new OrderPaymentStarted(order.id(), 2, NOW));
  }

  @ParameterizedTest
  @EnumSource(
      value = OrderStatus.class,
      names = {"PAYING", "PAID", "SHIPPED", "CANCELLED", "REFUNDED"})
  @DisplayName("No se confirma un pedido que no está pendiente")
  void should_reject_confirmation_when_order_is_not_pending(OrderStatus status) {
    Order order =
        Order.restore(UUID.randomUUID(), CUSTOMER, status, List.of(new OrderLine(A, 3)), 5);
    assertThatThrownBy(() -> order.confirm(NOW)).isInstanceOf(OrderNotConfirmableException.class);
    assertThat(order.status()).isEqualTo(status);
    assertThat(order.version()).isEqualTo(5);
    assertThat(order.pullEvents()).isEmpty();
  }

  @ParameterizedTest
  @EnumSource(
      value = OrderStatus.class,
      names = {"PENDING", "PAID", "SHIPPED", "CANCELLED", "REFUNDED"})
  @DisplayName("Solo se registra el pago en curso")
  void should_reject_payment_when_order_is_not_paying(OrderStatus status) {
    Order order =
        Order.restore(UUID.randomUUID(), CUSTOMER, status, List.of(new OrderLine(A, 3)), 5);
    assertThatThrownBy(() -> order.registerPayment(NOW, AMOUNT))
        .isInstanceOf(OrderNotConfirmableException.class);
    assertThat(order.status()).isEqualTo(status);
    assertThat(order.version()).isEqualTo(5);
    assertThat(order.pullEvents()).isEmpty();
  }

  @Test
  @DisplayName("Confirmación conserva el importe fijado")
  void should_preserve_fixed_amount_when_payment_is_registered() {
    Order order = Order.place(CUSTOMER, List.of(new OrderLine(A, 1)), CREATION);
    order.pullEvents();
    order.confirm(NOW);
    order.pullEvents();
    order.registerPayment(NOW, AMOUNT);
    assertThat(order.pullEvents())
        .containsExactly(
            new OrderConfirmed(
                order.id(),
                List.of(new OrderLine(A, 1)),
                3,
                NOW,
                new OrderConfirmation(AMOUNT, OrderStatus.PAYING)));
  }

  @Test
  @DisplayName("Los eventos se acumulan y se extraen una sola vez")
  void should_drain_events_when_payment_and_cancellation_are_registered() {
    Order order =
        Order.place(CUSTOMER, List.of(new OrderLine(A, 3), new OrderLine(B, 2)), CREATION);
    order.confirm(NOW);
    order.registerPayment(NOW, AMOUNT);
    assertThat(order.status()).isEqualTo(OrderStatus.PAID);
    order.cancel(NOW);
    assertThat(order.status()).isEqualTo(OrderStatus.CANCELLED);
    assertThat(order.pullEvents())
        .containsExactly(
            new OrderPlaced(order.id(), CUSTOMER, 1, CREATION, order.lines()),
            new OrderPaymentStarted(order.id(), 2, NOW),
            new OrderConfirmed(
                order.id(),
                List.of(new OrderLine(A, 3), new OrderLine(B, 2)),
                3,
                NOW,
                new OrderConfirmation(AMOUNT, OrderStatus.PAYING)),
            new OrderCancelled(order.id(), order.lines(), 4, NOW, OrderStatus.PAID));
    assertThat(order.version()).isEqualTo(4);
    assertThat(order.pullEvents()).isEmpty();
  }

  @Test
  void should_reject_order_when_product_repeated() {
    assertThatThrownBy(
            () ->
                Order.place(CUSTOMER, List.of(new OrderLine(A, 2), new OrderLine(A, 3)), CREATION))
        .isInstanceOf(DuplicateProductException.class);
  }

  @Test
  void should_return_cancelled_order_when_cancel_from_pending() {
    Order order = Order.place(CUSTOMER, List.of(new OrderLine(A, 3)), CREATION);

    order.cancel(NOW);

    assertThat(order.status()).isEqualTo(OrderStatus.CANCELLED);
    assertThat(order.customerId()).isEqualTo(CUSTOMER);
    assertThat(order.lines()).containsExactly(new OrderLine(A, 3));
    assertThat(order.version()).isEqualTo(2);
  }

  @Test
  void should_return_cancelled_order_when_cancel_from_paid() {
    Order order =
        Order.restore(
            UUID.randomUUID(), CUSTOMER, OrderStatus.PAID, List.of(new OrderLine(A, 3)), 3);

    order.cancel(NOW);

    assertThat(order.status()).isEqualTo(OrderStatus.CANCELLED);
    assertThat(order.version()).isEqualTo(4);
    assertThat(order.pullEvents())
        .containsExactly(new OrderCancelled(order.id(), order.lines(), 4, NOW, OrderStatus.PAID));
  }

  @Test
  void should_throw_order_not_cancellable_when_cancel_from_shipped() {
    Order order =
        Order.restore(
            UUID.randomUUID(), CUSTOMER, OrderStatus.SHIPPED, List.of(new OrderLine(A, 3)), 1);

    assertThatThrownBy(() -> order.cancel(NOW)).isInstanceOf(OrderNotCancellableException.class);
  }

  @Test
  void should_throw_order_not_cancellable_when_cancel_from_cancelled() {
    Order order =
        Order.restore(
            UUID.randomUUID(), CUSTOMER, OrderStatus.CANCELLED, List.of(new OrderLine(A, 3)), 1);

    assertThatThrownBy(() -> order.cancel(NOW)).isInstanceOf(OrderNotCancellableException.class);
  }

  @Test
  @DisplayName("Abandonar y reintentar conserva versiones consecutivas")
  void should_continue_versions_when_payment_is_abandoned_and_retried() {
    Order order = Order.place(CUSTOMER, List.of(new OrderLine(A, 1)), CREATION);
    order.pullEvents();
    order.confirm(NOW);
    order.abandonPayment(NOW);
    order.confirm(NOW);
    order.registerPayment(NOW, AMOUNT);
    assertThat(order.version()).isEqualTo(5);
    assertThat(order.status()).isEqualTo(OrderStatus.PAID);
    var events = order.pullEvents();
    assertThat(events)
        .containsExactly(
            new OrderPaymentStarted(order.id(), 2, NOW),
            new OrderPaymentAbandoned(order.id(), 3, NOW),
            new OrderPaymentStarted(order.id(), 4, NOW),
            new OrderConfirmed(
                order.id(),
                List.of(new OrderLine(A, 1)),
                5,
                NOW,
                new OrderConfirmation(AMOUNT, OrderStatus.PAYING)));
    assertThatThrownBy(events::clear).isInstanceOf(UnsupportedOperationException.class);
    assertThat(order.pullEvents()).isEmpty();
  }

  @ParameterizedTest
  @EnumSource(
      value = OrderStatus.class,
      names = {"PENDING", "PAID", "SHIPPED", "CANCELLED", "REFUNDED"})
  void should_preserve_version_when_abandonment_is_invalid(OrderStatus status) {
    Order order = Order.restore(UUID.randomUUID(), CUSTOMER, status, List.of(), 7);
    assertThatThrownBy(() -> order.abandonPayment(NOW))
        .isInstanceOf(OrderNotConfirmableException.class);
    assertThat(order.status()).isEqualTo(status);
    assertThat(order.version()).isEqualTo(7);
    assertThat(order.pullEvents()).isEmpty();
  }

  @Test
  void should_preserve_state_when_version_would_overflow() {
    Order order =
        Order.restore(
            UUID.randomUUID(), CUSTOMER, OrderStatus.PENDING, List.of(), Integer.MAX_VALUE);
    assertThatThrownBy(() -> order.confirm(NOW)).isInstanceOf(ArithmeticException.class);
    assertThat(order.status()).isEqualTo(OrderStatus.PENDING);
    assertThat(order.version()).isEqualTo(Integer.MAX_VALUE);
    assertThat(order.pullEvents()).isEmpty();
  }

  @Test
  void should_reject_version_when_restoring_non_positive_version() {
    assertThatThrownBy(
            () -> Order.restore(UUID.randomUUID(), CUSTOMER, OrderStatus.PENDING, List.of(), 0))
        .isInstanceOf(InvalidOrderException.class);
  }

  @Test
  void should_copy_names_and_event_lines_when_inputs_are_mutated() {
    var names = new java.util.HashMap<UUID, String>();
    names.put(A, "Original");
    var creation = new OrderCreation("Cliente", names, NOW);
    Order order = Order.place(CUSTOMER, List.of(new OrderLine(A, 1)), creation);
    names.clear();
    var placed = (OrderPlaced) order.pullEvents().getFirst();
    assertThat(placed.creation().productNames()).containsEntry(A, "Original");
    assertThatThrownBy(() -> placed.creation().productNames().clear())
        .isInstanceOf(UnsupportedOperationException.class);
    assertThatThrownBy(() -> placed.lines().clear())
        .isInstanceOf(UnsupportedOperationException.class);
  }

  @Test
  @DisplayName("Confirmación orquestada conserva origen e importe")
  void should_confirm_from_pending_with_pending_origin_when_checkout_succeeds() {
    Order order = Order.place(CUSTOMER, List.of(new OrderLine(A, 2)), CREATION);
    order.pullEvents();
    order.confirmCheckout(NOW, AMOUNT);
    assertThat(order.status()).isEqualTo(OrderStatus.PAID);
    assertThat(order.version()).isEqualTo(2);
    assertThat(order.pullEvents())
        .containsExactly(
            new OrderConfirmed(
                order.id(),
                List.of(new OrderLine(A, 2)),
                2,
                NOW,
                new OrderConfirmation(AMOUNT, OrderStatus.PENDING)));
  }

  @ParameterizedTest
  @EnumSource(
      value = OrderStatus.class,
      names = {"PAYING", "PAID", "SHIPPED", "CANCELLED", "REFUNDED", "REJECTED"})
  void should_reject_checkout_confirmation_when_status_is_not_pending(OrderStatus status) {
    Order order =
        Order.restore(UUID.randomUUID(), CUSTOMER, status, List.of(new OrderLine(A, 3)), 5);
    assertThatThrownBy(() -> order.confirmCheckout(NOW, AMOUNT))
        .isInstanceOf(OrderNotConfirmableException.class);
    assertThat(order.status()).isEqualTo(status);
    assertThat(order.version()).isEqualTo(5);
    assertThat(order.pullEvents()).isEmpty();
  }

  @Test
  @DisplayName("Rechazo desde PENDING conserva identidad, líneas y motivo")
  void should_reject_from_pending_preserving_lines_and_reason_when_checkout_fails() {
    Order order = Order.place(CUSTOMER, List.of(new OrderLine(A, 2)), CREATION);
    order.pullEvents();
    OrderRejection rejection = new OrderRejection(SAGA, CheckoutFailureReason.INSUFFICIENT_STOCK);
    order.rejectCheckout(NOW, rejection);
    assertThat(order.status()).isEqualTo(OrderStatus.REJECTED);
    assertThat(order.version()).isEqualTo(2);
    assertThat(order.lines()).containsExactly(new OrderLine(A, 2));
    assertThat(order.pullEvents())
        .containsExactly(
            new OrderRejected(order.id(), List.of(new OrderLine(A, 2)), 2, NOW, rejection));
  }

  @ParameterizedTest
  @EnumSource(
      value = OrderStatus.class,
      names = {"PAYING", "PAID", "SHIPPED", "CANCELLED", "REFUNDED", "REJECTED"})
  void should_reject_rejection_when_status_is_not_pending(OrderStatus status) {
    Order order =
        Order.restore(UUID.randomUUID(), CUSTOMER, status, List.of(new OrderLine(A, 3)), 5);
    OrderRejection rejection = new OrderRejection(SAGA, CheckoutFailureReason.PAYMENT_DECLINED);
    assertThatThrownBy(() -> order.rejectCheckout(NOW, rejection))
        .isInstanceOf(OrderNotRejectableException.class);
    assertThat(order.status()).isEqualTo(status);
    assertThat(order.version()).isEqualTo(5);
    assertThat(order.pullEvents()).isEmpty();
  }
}
