package com.codeja.master_acdc.ordering;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.Mockito.doAnswer;

import com.codeja.master_acdc.ordering.domain.checkout.CheckoutSaga;
import com.codeja.master_acdc.ordering.domain.model.Order;
import com.codeja.master_acdc.ordering.domain.model.OrderLine;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

class CheckoutTimeoutConcurrencyIT extends CheckoutTimeoutSupport {
  private static final UUID PRODUCT = UUID.fromString("11111111-1111-1111-1111-111111111111");
  private static final Instant AT = Instant.parse("2026-12-01T10:00:00Z");

  @Test
  @DisplayName("Dos pasadas concurrentes procesan cada vencimiento una vez")
  void should_process_each_deadline_once_when_two_jobs_overlap() throws Exception {
    stock(PRODUCT, 10);
    List<UUID> sagas = List.of(due(AT.minusSeconds(3)), due(AT.minusSeconds(2)));
    advanceClockTo(AT);
    CountDownLatch loaded = new CountDownLatch(2);
    CountDownLatch release = new CountDownLatch(1);
    doAnswer(
            invocation -> {
              Object result = invocation.callRealMethod();
              loaded.countDown();
              release.await(10, TimeUnit.SECONDS);
              return result;
            })
        .when(spiedCheckoutSagas)
        .loadOverdue(any(), any());
    ExecutorService pool = Executors.newFixedThreadPool(2);
    try {
      Future<?> first = pool.submit(() -> checkoutTimeoutJob.runOnce());
      Future<?> second = pool.submit(() -> checkoutTimeoutJob.runOnce());
      assertThat(loaded.await(10, TimeUnit.SECONDS)).isTrue();
      release.countDown();
      first.get(20, TimeUnit.SECONDS);
      second.get(20, TimeUnit.SECONDS);
    } finally {
      pool.shutdownNow();
    }

    for (UUID sagaId : sagas) {
      assertAdvancedOnce(sagaId);
    }
  }

  @Test
  @DisplayName("Fallo de una compra no revierte las demás")
  void should_continue_other_sagas_when_one_transaction_fails() {
    stock(PRODUCT, 10);
    UUID healthy = due(AT.minusSeconds(3));
    UUID failing = due(AT.minusSeconds(2));
    UUID later = due(AT.minusSeconds(1));
    advanceClockTo(AT);
    doAnswer(
            invocation -> {
              CheckoutSaga saga = invocation.getArgument(0);
              if (saga.sagaId().equals(failing)) {
                throw new IllegalStateException("save failed");
              }
              return invocation.callRealMethod();
            })
        .when(spiedCheckoutSagas)
        .save(any(), anyInt());

    checkoutTimeoutJob.runOnce();

    assertAdvancedOnce(healthy);
    assertAdvancedOnce(later);
    assertUntouched(failing);
    assertThat(available(PRODUCT)).isEqualTo(10);

    doAnswer(invocation -> invocation.callRealMethod())
        .when(spiedCheckoutSagas)
        .save(any(), anyInt());
    checkoutTimeoutJob.runOnce();
    assertAdvancedOnce(failing);
    PurchaseSnapshot applied = purchaseSnapshot();
    checkoutTimeoutJob.runOnce();
    applied.assertSame(purchaseSnapshot());
  }

  private UUID due(Instant deadline) {
    Order order = pendingOrder(List.of(new OrderLine(PRODUCT, 2)));
    return stagedSaga(UUID.randomUUID(), order.id(), reserving(deadline));
  }

  private void assertAdvancedOnce(UUID sagaId) {
    assertThat(sagaState(sagaId)).isEqualTo("RELEASING_STOCK");
    assertThat(sagaVersion(sagaId)).isEqualTo(2);
    assertThat(commands(CheckoutKafka.INVENTORY_COMMANDS, sagaId)).isEqualTo(1);
    assertThat(orderStatus(orderId(sagaId))).isEqualTo("PENDING");
  }

  private void assertUntouched(UUID sagaId) {
    assertThat(sagaState(sagaId)).isEqualTo("RESERVING_STOCK");
    assertThat(sagaVersion(sagaId)).isEqualTo(1);
    assertThat(commands(CheckoutKafka.INVENTORY_COMMANDS, sagaId)).isZero();
  }
}
