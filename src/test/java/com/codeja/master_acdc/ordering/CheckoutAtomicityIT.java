package com.codeja.master_acdc.ordering;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.Mockito.doThrow;

import com.codeja.master_acdc.ordering.domain.checkout.CheckoutFailureReason;
import com.codeja.master_acdc.ordering.domain.checkout.CheckoutReply;
import com.codeja.master_acdc.ordering.domain.model.Order;
import com.codeja.master_acdc.ordering.domain.model.OrderLine;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.orm.ObjectOptimisticLockingFailureException;

class CheckoutAtomicityIT extends CheckoutSupport {
  private static final UUID PRODUCT = UUID.fromString("11111111-1111-1111-1111-111111111111");

  @Test
  @DisplayName("Fallo al encolar reserva revierte el inicio")
  void should_rollback_start_when_enqueue_fails() {
    Order order = pendingOrder(List.of(new OrderLine(PRODUCT, 2)));
    stock(PRODUCT, 10);
    UUID saga = UUID.randomUUID();
    doThrow(new IllegalStateException("enqueue failed"))
        .when(spiedCheckoutCommands)
        .enqueue(anyList());

    assertThatThrownBy(() -> start(saga, order, "25.30")).isInstanceOf(IllegalStateException.class);

    assertThat(sagaState(saga)).isNull();
    assertThat(commands(CheckoutKafka.INVENTORY_COMMANDS, saga)).isZero();
    assertThat(orderStatus(order.id())).isEqualTo("PENDING");
    assertThat(available(PRODUCT)).isEqualTo(10);
  }

  @Test
  @DisplayName("Fallo local o de mensajes revierte la respuesta")
  void should_rollback_reply_when_enqueue_fails() {
    UUID saga = reserving();
    doThrow(new IllegalStateException("enqueue failed"))
        .when(spiedCheckoutCommands)
        .enqueue(anyList());

    assertThatThrownBy(() -> handleReply.handle(new CheckoutReply.StockReserved(saga)))
        .isInstanceOf(IllegalStateException.class);

    assertThat(sagaState(saga)).isEqualTo("RESERVING_STOCK");
    assertThat(sagaVersion(saga)).isEqualTo(1);
    assertThat(commands(CheckoutKafka.PAYMENTS_COMMANDS, saga)).isZero();
  }

  @Test
  void should_rollback_reply_when_event_publication_fails() {
    UUID saga = capturing();
    UUID orderId = orderId(saga);
    doThrow(new IllegalStateException("publish failed")).when(spiedOrderEvents).publish(anyList());

    assertThatThrownBy(() -> handleReply.handle(new CheckoutReply.PaymentCaptured(saga)))
        .isInstanceOf(IllegalStateException.class);

    assertThat(sagaState(saga)).isEqualTo("CAPTURING_PAYMENT");
    assertThat(orderStatus(orderId)).isEqualTo("PENDING");
    assertThat(events(orderId)).isEmpty();
  }

  @Test
  void should_rollback_reply_when_order_write_loses() {
    UUID saga = reserving();
    UUID orderId = orderId(saga);
    doThrow(new ObjectOptimisticLockingFailureException(Order.class, orderId))
        .when(spiedOrders)
        .rejectIfPending(any(), anyInt());

    assertThatThrownBy(
            () ->
                handleReply.handle(
                    new CheckoutReply.StockRejected(
                        saga, CheckoutFailureReason.INSUFFICIENT_STOCK)))
        .isInstanceOf(ObjectOptimisticLockingFailureException.class);

    assertThat(sagaState(saga)).isEqualTo("RESERVING_STOCK");
    assertThat(sagaVersion(saga)).isEqualTo(1);
    assertThat(orderStatus(orderId)).isEqualTo("PENDING");
  }

  private UUID reserving() {
    Order order = pendingOrder(List.of(new OrderLine(PRODUCT, 2)));
    UUID saga = UUID.randomUUID();
    start(saga, order, "25.30");
    jdbc.update("delete from checkout_command_outbox where saga_id = ?", saga);
    return saga;
  }

  private UUID capturing() {
    Order order = pendingOrder(List.of(new OrderLine(PRODUCT, 2)));
    stock(PRODUCT, 10);
    UUID saga = UUID.randomUUID();
    start(saga, order, "25.30");
    settleCheckout();
    return saga;
  }

  private UUID orderId(UUID saga) {
    return jdbc.queryForObject("select order_id from checkout_saga where id = ?", UUID.class, saga);
  }
}
