package com.codeja.master_acdc.ordering.infrastructure.adapters.in.messaging;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.doAnswer;

import com.codeja.master_acdc.ordering.CheckoutKafka;
import com.codeja.master_acdc.ordering.CheckoutSupport;
import com.codeja.master_acdc.ordering.domain.checkout.CheckoutReply;
import com.codeja.master_acdc.ordering.domain.model.Order;
import com.codeja.master_acdc.ordering.domain.model.OrderLine;
import java.time.Duration;
import java.util.Arrays;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.orm.ObjectOptimisticLockingFailureException;

class CheckoutReplyConcurrencyIT extends CheckoutSupport {
  private static final UUID PRODUCT = UUID.fromString("11111111-1111-1111-1111-111111111111");

  @Test
  @DisplayName("Dos respuestas concurrentes conservan un único avance")
  void should_keep_one_advance_when_two_use_cases_load_same_version() throws Exception {
    UUID saga = reserving();

    List<Throwable> results = raceTwoUseCases(saga);

    assertThat(results.stream().filter(result -> result == null)).hasSize(1);
    Throwable loser = results.stream().filter(result -> result != null).findFirst().orElseThrow();
    assertThat(loser).isInstanceOf(ObjectOptimisticLockingFailureException.class);
    assertThat(KafkaConsumerFailurePolicy.classify(loser))
        .isEqualTo(KafkaConsumerFailurePolicy.Category.INFRASTRUCTURE);
    assertSingleAdvance(saga);

    sendReply(CheckoutKafka.stockReserved(saga), saga);
    settleCheckout();
    assertSingleAdvance(saga);
  }

  @Test
  @DisplayName("Dos respuestas concurrentes conservan un único avance")
  void should_redeliver_when_listener_loses_to_concurrent_use_case() throws Exception {
    UUID saga = reserving();

    raceListenerAgainstUseCase(saga);
    settleCheckout();

    assertSingleAdvance(saga);
  }

  private List<Throwable> raceTwoUseCases(UUID saga) throws Exception {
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
        .load(saga);
    ExecutorService pool = Executors.newFixedThreadPool(2);
    try {
      Future<Throwable> first = pool.submit(handle(saga));
      Future<Throwable> second = pool.submit(handle(saga));
      assertThat(loaded.await(10, TimeUnit.SECONDS)).isTrue();
      release.countDown();
      return Arrays.asList(first.get(), second.get());
    } finally {
      pool.shutdownNow();
    }
  }

  private void raceListenerAgainstUseCase(UUID saga) throws Exception {
    ThreadLocal<Boolean> manual = new ThreadLocal<>();
    CountDownLatch listenerLoaded = new CountDownLatch(1);
    CountDownLatch releaseListener = new CountDownLatch(1);
    doAnswer(
            invocation -> {
              Object result = invocation.callRealMethod();
              if (!Boolean.TRUE.equals(manual.get())) {
                listenerLoaded.countDown();
                releaseListener.await(10, TimeUnit.SECONDS);
              }
              return result;
            })
        .when(spiedCheckoutSagas)
        .load(saga);
    ExecutorService pool = Executors.newSingleThreadExecutor();
    try {
      Future<Void> manualCall = pool.submit(() -> manualUseCase(saga, manual));
      sendReply(CheckoutKafka.stockReserved(saga), saga);
      assertThat(listenerLoaded.await(10, TimeUnit.SECONDS)).isTrue();
      manualCall.get(10, TimeUnit.SECONDS);
      releaseListener.countDown();
    } finally {
      pool.shutdownNow();
    }
  }

  private Void manualUseCase(UUID saga, ThreadLocal<Boolean> manual) {
    manual.set(Boolean.TRUE);
    try {
      handleReply.handle(new CheckoutReply.StockReserved(saga));
      return null;
    } finally {
      manual.remove();
    }
  }

  private void assertSingleAdvance(UUID saga) {
    assertThat(sagaState(saga)).isEqualTo("CAPTURING_PAYMENT");
    assertThat(commands(CheckoutKafka.PAYMENTS_COMMANDS, saga)).isEqualTo(1);
    assertThat(
            kafkaClient()
                .noRecords(CheckoutKafka.REPLIES_DLT, saga.toString(), Duration.ofSeconds(2)))
        .isTrue();
  }

  private UUID reserving() {
    Order order = pendingOrder(List.of(new OrderLine(PRODUCT, 2)));
    UUID saga = UUID.randomUUID();
    start(saga, order, "25.30");
    jdbc.update("delete from checkout_command_outbox where saga_id = ?", saga);
    return saga;
  }

  private Callable<Throwable> handle(UUID saga) {
    return () -> {
      try {
        handleReply.handle(new CheckoutReply.StockReserved(saga));
        return null;
      } catch (ObjectOptimisticLockingFailureException failure) {
        return failure;
      }
    };
  }
}
