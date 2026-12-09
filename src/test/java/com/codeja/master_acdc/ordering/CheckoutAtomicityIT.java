package com.codeja.master_acdc.ordering;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.Mockito.doCallRealMethod;
import static org.mockito.Mockito.doThrow;

import com.codeja.master_acdc.ordering.domain.checkout.CheckoutFailureReason;
import com.codeja.master_acdc.ordering.domain.checkout.CheckoutReply;
import com.codeja.master_acdc.ordering.domain.model.Order;
import com.codeja.master_acdc.ordering.domain.model.OrderLine;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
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
    assertThat(progressRows(order.id())).isEmpty();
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
    assertThat(progressRows(orderId))
        .extracting(ProgressRow::step)
        .containsExactly("CHECKOUT_STARTED", "STOCK_RESERVED");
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

  @ParameterizedTest
  @EnumSource(LocalEffect.class)
  @DisplayName("Fallo al aplicar efecto local revierte el avance")
  void should_rollback_and_reapply_reply_when_local_effect_fails(LocalEffect effect) {
    UUID saga = sagaInStateFor(effect);
    CheckoutReply reply = replyFor(effect, saga);
    injectFailure(effect);
    PurchaseSnapshot before = purchaseSnapshot();

    assertThatThrownBy(() -> handleReply.handle(reply)).isInstanceOf(IllegalStateException.class);

    before.assertSame(purchaseSnapshot());
    clearFailure(effect);
    handleReply.handle(reply);
    assertApplied(effect, saga);
    PurchaseSnapshot after = purchaseSnapshot();
    handleReply.handle(reply);
    after.assertSame(purchaseSnapshot());
  }

  private enum LocalEffect {
    PUBLISH_CONFIRMATION,
    REJECTION_WRITE,
    REMOTE_ENQUEUE
  }

  private UUID sagaInStateFor(LocalEffect effect) {
    return switch (effect) {
      case PUBLISH_CONFIRMATION -> capturing();
      case REJECTION_WRITE, REMOTE_ENQUEUE -> reserving();
    };
  }

  private static CheckoutReply replyFor(LocalEffect effect, UUID saga) {
    return switch (effect) {
      case PUBLISH_CONFIRMATION -> new CheckoutReply.PaymentCaptured(saga);
      case REJECTION_WRITE ->
          new CheckoutReply.StockRejected(saga, CheckoutFailureReason.INSUFFICIENT_STOCK);
      case REMOTE_ENQUEUE -> new CheckoutReply.StockReserved(saga);
    };
  }

  private void injectFailure(LocalEffect effect) {
    Runnable injection =
        switch (effect) {
          case PUBLISH_CONFIRMATION ->
              () ->
                  doThrow(new IllegalStateException("publish failed"))
                      .when(spiedOrderEvents)
                      .publish(anyList());
          case REJECTION_WRITE ->
              () ->
                  doThrow(new IllegalStateException("reject failed"))
                      .when(spiedOrders)
                      .rejectIfPending(any(), anyInt());
          case REMOTE_ENQUEUE ->
              () ->
                  doThrow(new IllegalStateException("enqueue failed"))
                      .when(spiedCheckoutCommands)
                      .enqueue(anyList());
        };
    injection.run();
  }

  private void clearFailure(LocalEffect effect) {
    Runnable clearing =
        switch (effect) {
          case PUBLISH_CONFIRMATION ->
              () -> doCallRealMethod().when(spiedOrderEvents).publish(anyList());
          case REJECTION_WRITE ->
              () -> doCallRealMethod().when(spiedOrders).rejectIfPending(any(), anyInt());
          case REMOTE_ENQUEUE ->
              () -> doCallRealMethod().when(spiedCheckoutCommands).enqueue(anyList());
        };
    clearing.run();
  }

  private void assertApplied(LocalEffect effect, UUID saga) {
    Runnable assertion =
        switch (effect) {
          case PUBLISH_CONFIRMATION -> () -> assertConfirmationApplied(saga);
          case REJECTION_WRITE -> () -> assertRejectionApplied(saga);
          case REMOTE_ENQUEUE -> () -> assertRemoteCommandEnqueued(saga);
        };
    assertion.run();
  }

  private void assertRemoteCommandEnqueued(UUID saga) {
    assertThat(sagaState(saga)).isEqualTo("CAPTURING_PAYMENT");
    assertThat(sagaVersion(saga)).isEqualTo(2);
    assertThat(commands(CheckoutKafka.PAYMENTS_COMMANDS, saga)).isEqualTo(1);
  }

  private void assertConfirmationApplied(UUID saga) {
    UUID orderId = orderId(saga);
    assertThat(sagaState(saga)).isEqualTo("ISSUING_INVOICE");
    assertThat(orderStatus(orderId)).isEqualTo("PAID");
    assertThat(events(orderId)).containsExactly("order.confirmed.v1");
    assertThat(available(PRODUCT)).isEqualTo(8);
  }

  private void assertRejectionApplied(UUID saga) {
    UUID orderId = orderId(saga);
    assertThat(sagaState(saga)).isEqualTo("FAILED");
    assertThat(orderStatus(orderId)).isEqualTo("REJECTED");
    assertThat(events(orderId)).containsExactly("order.rejected.v1");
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
