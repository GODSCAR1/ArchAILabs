package com.codeja.master_acdc.ordering;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.doAnswer;

import com.codeja.master_acdc.ordering.domain.checkout.CheckoutReply;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.orm.ObjectOptimisticLockingFailureException;

class CheckoutProgressAtomicityIT extends CheckoutTimeoutSupport {
  private static final String BLOCK_PROGRESS =
      "alter table outbox_event add constraint no_checkout_progress_test "
          + "check (event_type <> 'order.checkout-progressed.v2') not valid";

  @Test
  @DisplayName("Fallo de historia revierte avance y comandos")
  void should_rollback_whole_operation_when_progress_insert_fails() throws Exception {
    UUID sagaId = accepted(2);
    settleCheckout();
    List<String> before = steps(sagaId);
    jdbc.execute(BLOCK_PROGRESS);
    try {
      assertThatThrownBy(() -> handleReply.handle(new CheckoutReply.PaymentCaptured(sagaId)))
          .isInstanceOf(DataIntegrityViolationException.class);
    } finally {
      jdbc.execute("alter table outbox_event drop constraint no_checkout_progress_test");
    }

    assertUnchangedAfterRollback(sagaId, before);

    handleReply.handle(new CheckoutReply.PaymentCaptured(sagaId));
    assertThat(sagaState(sagaId)).isEqualTo("ISSUING_INVOICE");
    assertThat(steps(sagaId)).hasSize(before.size() + 2);
    assertThat(steps(sagaId)).endsWith("PAYMENT_CAPTURED", "INVOICE_REQUESTED");
    assertThat(events(sagaId)).containsExactly("order.placed.v1", "order.confirmed.v1");
  }

  private void assertUnchangedAfterRollback(UUID sagaId, List<String> before) {
    assertThat(sagaState(sagaId)).isEqualTo("CAPTURING_PAYMENT");
    assertThat(sagaVersion(sagaId)).isEqualTo(2);
    assertThat(orderStatus(sagaId)).isEqualTo("PENDING");
    assertThat(steps(sagaId)).isEqualTo(before);
    assertThat(events(sagaId)).containsExactly("order.placed.v1");
  }

  @Test
  @DisplayName("Conflicto de progreso no deja historia parcial")
  void should_keep_winner_steps_only_when_two_replies_race() throws Exception {
    UUID sagaId = accepted(2);
    settleCheckout();
    CountDownLatch loaded = new CountDownLatch(1);
    CountDownLatch release = new CountDownLatch(1);
    var manual = new ThreadLocal<Boolean>();
    doAnswer(
            invocation -> {
              Object result = invocation.callRealMethod();
              if (Boolean.TRUE.equals(manual.get())) {
                loaded.countDown();
                release.await(10, TimeUnit.SECONDS);
              }
              return result;
            })
        .when(spiedCheckoutSagas)
        .load(sagaId);

    ExecutorService pool = Executors.newSingleThreadExecutor();
    try {
      Future<Throwable> loser = pool.submit(() -> declinedThatLoses(sagaId, manual));
      assertThat(loaded.await(10, TimeUnit.SECONDS)).isTrue();
      handleReply.handle(new CheckoutReply.PaymentCaptured(sagaId));
      assertThat(sagaState(sagaId)).isEqualTo("ISSUING_INVOICE");
      release.countDown();
      assertThat(loser.get(20, TimeUnit.SECONDS))
          .isInstanceOf(ObjectOptimisticLockingFailureException.class);
    } finally {
      pool.shutdownNow();
    }

    assertWinnerOnly(sagaId);
    handleReply.handle(new CheckoutReply.PaymentDeclined(sagaId));
    assertWinnerOnly(sagaId);
    assertThat(sagaVersion(sagaId)).isEqualTo(3);
  }

  private void assertWinnerOnly(UUID sagaId) {
    assertThat(sagaState(sagaId)).isEqualTo("ISSUING_INVOICE");
    assertThat(steps(sagaId))
        .containsExactly(
            "CHECKOUT_STARTED", "STOCK_RESERVED", "PAYMENT_CAPTURED", "INVOICE_REQUESTED");
    assertThat(events(sagaId)).containsExactly("order.placed.v1", "order.confirmed.v1");
    assertThat(commands(CheckoutKafka.INVENTORY_COMMANDS, sagaId)).isEqualTo(1);
  }

  private Throwable declinedThatLoses(UUID sagaId, ThreadLocal<Boolean> manual) {
    manual.set(Boolean.TRUE);
    try {
      handleReply.handle(new CheckoutReply.PaymentDeclined(sagaId));
      return null;
    } catch (ObjectOptimisticLockingFailureException failure) {
      return failure;
    } finally {
      manual.remove();
    }
  }

  private List<String> steps(UUID orderId) {
    return progressRows(orderId).stream().map(ProgressRow::step).toList();
  }
}
