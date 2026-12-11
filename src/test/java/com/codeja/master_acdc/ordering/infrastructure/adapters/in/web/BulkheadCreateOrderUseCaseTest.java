package com.codeja.master_acdc.ordering.infrastructure.adapters.in.web;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.codeja.master_acdc.ordering.application.port.CreateOrderUseCase;
import com.codeja.master_acdc.ordering.application.port.OrderDetail;
import com.codeja.master_acdc.ordering.application.port.PlaceOrderCommand;
import com.codeja.master_acdc.ordering.domain.model.OrderLine;
import com.codeja.master_acdc.ordering.domain.model.OrderStatus;
import com.codeja.master_acdc.ordering.domain.model.RequestedOrderLine;
import io.github.resilience4j.bulkhead.Bulkhead;
import io.github.resilience4j.bulkhead.BulkheadConfig;
import java.time.Duration;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

class BulkheadCreateOrderUseCaseTest {
  private static final UUID PRODUCT = UUID.randomUUID();

  @Test
  void should_delegate_when_capacity_is_available() {
    var expected = detail();
    var bulkhead = bulkhead(1);
    var decorator = new BulkheadCreateOrderUseCase(command -> expected, bulkhead);

    assertThat(decorator.create(command(UUID.randomUUID()))).isEqualTo(expected);
  }

  @Test
  @DisplayName("Cupo de creación agotado se rechaza")
  void should_reject_when_bulkhead_is_full() throws Exception {
    var entered = new CountDownLatch(1);
    var release = new CountDownLatch(1);
    var calls = new AtomicInteger();
    var decorator = new BulkheadCreateOrderUseCase(blocking(entered, release, calls), bulkhead(1));

    try (ExecutorService executor = Executors.newSingleThreadExecutor()) {
      executor.submit(() -> decorator.create(command(UUID.randomUUID())));
      assertThat(entered.await(5, TimeUnit.SECONDS)).isTrue();

      assertThatThrownBy(() -> decorator.create(command(UUID.randomUUID())))
          .isInstanceOf(CheckoutCapacityExceededException.class);
      assertThat(calls).hasValue(1);

      release.countDown();
    }
  }

  @Test
  @DisplayName("El límite es global entre sujetos")
  void should_reject_other_subject_when_bulkhead_is_full() throws Exception {
    var entered = new CountDownLatch(1);
    var release = new CountDownLatch(1);
    var decorator =
        new BulkheadCreateOrderUseCase(
            blocking(entered, release, new AtomicInteger()), bulkhead(1));

    try (ExecutorService executor = Executors.newSingleThreadExecutor()) {
      executor.submit(() -> decorator.create(command(UUID.randomUUID())));
      assertThat(entered.await(5, TimeUnit.SECONDS)).isTrue();

      assertThatThrownBy(() -> decorator.create(command(UUID.randomUUID())))
          .isInstanceOf(CheckoutCapacityExceededException.class);

      release.countDown();
    }
  }

  @Test
  void should_allow_again_when_the_running_creation_finishes() throws Exception {
    var entered = new CountDownLatch(1);
    var release = new CountDownLatch(1);
    var bulkhead = bulkhead(1);
    var decorator =
        new BulkheadCreateOrderUseCase(blocking(entered, release, new AtomicInteger()), bulkhead);

    try (ExecutorService executor = Executors.newSingleThreadExecutor()) {
      var running = executor.submit(() -> decorator.create(command(UUID.randomUUID())));
      assertThat(entered.await(5, TimeUnit.SECONDS)).isTrue();
      release.countDown();
      running.get(5, TimeUnit.SECONDS);
    }

    assertThat(decorator.create(command(UUID.randomUUID())).status())
        .isEqualTo(OrderStatus.PENDING);
  }

  private static Bulkhead bulkhead(int maxConcurrentCalls) {
    return Bulkhead.of(
        "checkout",
        BulkheadConfig.custom()
            .maxConcurrentCalls(maxConcurrentCalls)
            .maxWaitDuration(Duration.ZERO)
            .build());
  }

  private CreateOrderUseCase blocking(
      CountDownLatch entered, CountDownLatch release, AtomicInteger calls) {
    return command -> {
      calls.incrementAndGet();
      entered.countDown();
      try {
        release.await(5, TimeUnit.SECONDS);
      } catch (InterruptedException interrupted) {
        Thread.currentThread().interrupt();
      }
      return detail();
    };
  }

  private static PlaceOrderCommand command(UUID customer) {
    return new PlaceOrderCommand(customer, List.of(new RequestedOrderLine(PRODUCT, 1)));
  }

  private static OrderDetail detail() {
    return new OrderDetail(
        UUID.randomUUID(), OrderStatus.PENDING, List.of(new OrderLine(PRODUCT, 1)), 1, false);
  }
}
