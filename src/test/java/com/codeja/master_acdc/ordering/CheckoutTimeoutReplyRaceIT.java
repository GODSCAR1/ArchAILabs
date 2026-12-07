package com.codeja.master_acdc.ordering;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.doAnswer;

import com.codeja.master_acdc.ordering.domain.checkout.CheckoutReply;
import com.codeja.master_acdc.ordering.domain.model.Order;
import com.codeja.master_acdc.ordering.domain.model.OrderLine;
import java.time.Duration;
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
import org.springframework.orm.ObjectOptimisticLockingFailureException;

class CheckoutTimeoutReplyRaceIT extends CheckoutTimeoutSupport {
  private static final UUID PRODUCT = UUID.fromString("11111111-1111-1111-1111-111111111111");
  private static final Instant AT = Instant.parse("2026-12-01T10:00:00Z");

  @Test
  @DisplayName("Respuesta gana antes de reclamar el vencimiento")
  void should_skip_old_deadline_when_reply_commits_before_claim() {
    UUID sagaId = stagedReserving();
    advanceClockTo(AT);
    assertThat(checkoutTimeouts.findOverdue()).contains(sagaId);

    handleReply.handle(new CheckoutReply.StockReserved(sagaId));
    checkoutTimeouts.handle(sagaId);

    assertThat(sagaState(sagaId)).isEqualTo("CAPTURING_PAYMENT");
    assertThat(sagaVersion(sagaId)).isEqualTo(2);
    assertThat(commands(CheckoutKafka.PAYMENTS_COMMANDS, sagaId)).isEqualTo(1);
    assertThat(commands(CheckoutKafka.INVENTORY_COMMANDS, sagaId)).isZero();
    assertThat(sagaReason(sagaId)).isNull();
  }

  @Test
  @DisplayName("Timeout gana frente a una respuesta con versión antigua")
  void should_redeliver_stale_reply_when_timeout_commits_first() throws Exception {
    UUID sagaId = stagedReserving();
    advanceClockTo(AT);
    assertThat(raceTimeoutAndStaleReply(sagaId))
        .isInstanceOf(ObjectOptimisticLockingFailureException.class);

    sendReply(CheckoutKafka.stockReserved(sagaId), sagaId);
    settleCheckout();

    assertThat(sagaState(sagaId)).isEqualTo("FAILED");
    assertThat(sagaReason(sagaId)).isEqualTo("INVENTORY_TIMEOUT");
    assertThat(sagaVersion(sagaId)).isEqualTo(3);
    assertThat(orderStatus(orderId(sagaId))).isEqualTo("REJECTED");
    assertThat(events(orderId(sagaId))).containsExactly("order.rejected.v1");
    assertThat(commands(CheckoutKafka.PAYMENTS_COMMANDS, sagaId)).isZero();
    assertThat(available(PRODUCT)).isEqualTo(10);
    assertThat(
            kafkaClient()
                .noRecords(CheckoutKafka.REPLIES_DLT, sagaId.toString(), Duration.ofSeconds(2)))
        .isTrue();
  }

  private Throwable raceTimeoutAndStaleReply(UUID sagaId) throws Exception {
    ThreadLocal<Boolean> manual = new ThreadLocal<>();
    CountDownLatch replyLoaded = new CountDownLatch(1);
    CountDownLatch releaseReply = new CountDownLatch(1);
    doAnswer(
            invocation -> {
              Object result = invocation.callRealMethod();
              if (Boolean.TRUE.equals(manual.get())) {
                replyLoaded.countDown();
                releaseReply.await(10, TimeUnit.SECONDS);
              }
              return result;
            })
        .when(spiedCheckoutSagas)
        .load(sagaId);
    ExecutorService pool = Executors.newSingleThreadExecutor();
    try {
      Future<Throwable> staleReply = pool.submit(() -> staleReply(sagaId, manual));
      assertThat(replyLoaded.await(10, TimeUnit.SECONDS)).isTrue();
      checkoutTimeouts.handle(sagaId);
      assertThat(sagaState(sagaId)).isEqualTo("RELEASING_STOCK");
      releaseReply.countDown();
      return staleReply.get(20, TimeUnit.SECONDS);
    } finally {
      pool.shutdownNow();
    }
  }

  private UUID stagedReserving() {
    Order order = pendingOrder(List.of(new OrderLine(PRODUCT, 2)));
    stock(PRODUCT, 10);
    return stagedSaga(UUID.randomUUID(), order.id(), reserving(AT));
  }

  private Throwable staleReply(UUID sagaId, ThreadLocal<Boolean> manual) {
    manual.set(Boolean.TRUE);
    try {
      handleReply.handle(new CheckoutReply.StockReserved(sagaId));
      return null;
    } catch (ObjectOptimisticLockingFailureException failure) {
      return failure;
    } finally {
      manual.remove();
    }
  }
}
