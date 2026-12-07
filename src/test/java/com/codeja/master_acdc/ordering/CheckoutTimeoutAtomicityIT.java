package com.codeja.master_acdc.ordering;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.Mockito.doCallRealMethod;
import static org.mockito.Mockito.doThrow;

import com.codeja.master_acdc.ordering.domain.model.Order;
import com.codeja.master_acdc.ordering.domain.model.OrderLine;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.springframework.transaction.support.TransactionTemplate;

class CheckoutTimeoutAtomicityIT extends CheckoutTimeoutSupport {
  private static final UUID PRODUCT = UUID.fromString("11111111-1111-1111-1111-111111111111");

  @ParameterizedTest
  @EnumSource(TimeoutEffect.class)
  @DisplayName("Fallo al guardar o encolar timeout revierte su avance")
  void should_rollback_and_retry_when_timeout_save_or_enqueue_fails(TimeoutEffect effect) {
    UUID sagaId = dueReserving();
    PurchaseSnapshot before = purchaseSnapshot();
    inject(effect);

    assertThatThrownBy(() -> checkoutTimeouts.handle(sagaId))
        .isInstanceOf(IllegalStateException.class);

    before.assertSame(purchaseSnapshot());
    clear(effect);
    checkoutTimeouts.handle(sagaId);
    assertApplied(sagaId);
    PurchaseSnapshot applied = purchaseSnapshot();
    checkoutTimeouts.handle(sagaId);
    applied.assertSame(purchaseSnapshot());
  }

  @Test
  @DisplayName("Un timeout confirma aunque la transacción exterior revierta")
  void should_commit_timeout_when_outer_transaction_rolls_back() {
    UUID sagaId = dueReserving();

    assertThatThrownBy(
            () ->
                new TransactionTemplate(manager)
                    .executeWithoutResult(
                        status -> {
                          checkoutTimeouts.handle(sagaId);
                          throw new IllegalStateException("outer rollback");
                        }))
        .isInstanceOf(IllegalStateException.class);

    assertApplied(sagaId);
  }

  private UUID dueReserving() {
    Order order = pendingOrder(List.of(new OrderLine(PRODUCT, 2)));
    stock(PRODUCT, 10);
    UUID sagaId = UUID.randomUUID();
    start(sagaId, order, "25.30");
    advanceToDeadline(sagaId);
    return sagaId;
  }

  private void assertApplied(UUID sagaId) {
    assertThat(sagaState(sagaId)).isEqualTo("RELEASING_STOCK");
    assertThat(sagaReason(sagaId)).isEqualTo("INVENTORY_TIMEOUT");
    assertThat(sagaVersion(sagaId)).isEqualTo(2);
    assertThat(commands(CheckoutKafka.INVENTORY_COMMANDS, sagaId)).isEqualTo(2);
    assertThat(
            jdbc.queryForObject(
                "select retries from checkout_saga where id = ?", Integer.class, sagaId))
        .isZero();
    assertThat(orderStatus(orderId(sagaId))).isEqualTo("PENDING");
    assertThat(available(PRODUCT)).isEqualTo(10);
  }

  private void inject(TimeoutEffect effect) {
    Runnable injection =
        switch (effect) {
          case SAVE ->
              () ->
                  doThrow(new IllegalStateException("save failed"))
                      .when(spiedCheckoutSagas)
                      .save(any(), anyInt());
          case ENQUEUE ->
              () ->
                  doThrow(new IllegalStateException("enqueue failed"))
                      .when(spiedCheckoutCommands)
                      .enqueue(anyList());
        };
    injection.run();
  }

  private void clear(TimeoutEffect effect) {
    Runnable clearing =
        switch (effect) {
          case SAVE -> () -> doCallRealMethod().when(spiedCheckoutSagas).save(any(), anyInt());
          case ENQUEUE -> () -> doCallRealMethod().when(spiedCheckoutCommands).enqueue(anyList());
        };
    clearing.run();
  }

  private enum TimeoutEffect {
    SAVE,
    ENQUEUE
  }
}
