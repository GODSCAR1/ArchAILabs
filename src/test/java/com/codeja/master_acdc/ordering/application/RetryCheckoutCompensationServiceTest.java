package com.codeja.master_acdc.ordering.application;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.argThat;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import com.codeja.master_acdc.ordering.domain.checkout.CheckoutCommand;
import com.codeja.master_acdc.ordering.domain.checkout.CheckoutFailure;
import com.codeja.master_acdc.ordering.domain.checkout.CheckoutFailureReason;
import com.codeja.master_acdc.ordering.domain.checkout.CheckoutPolicy;
import com.codeja.master_acdc.ordering.domain.checkout.CheckoutProgress;
import com.codeja.master_acdc.ordering.domain.checkout.CheckoutSaga;
import com.codeja.master_acdc.ordering.domain.checkout.CheckoutState;
import com.codeja.master_acdc.ordering.domain.checkout.CompensationStep;
import com.codeja.master_acdc.ordering.domain.checkout.StoredCheckoutSaga;
import com.codeja.master_acdc.ordering.domain.exception.CheckoutCompensationNotStuckException;
import com.codeja.master_acdc.ordering.domain.exception.OrderNotFoundException;
import com.codeja.master_acdc.ordering.domain.model.OrderLine;
import com.codeja.master_acdc.ordering.domain.port.CheckoutSagaStore;
import com.codeja.master_acdc.ordering.domain.port.PublishCheckoutEvents;
import java.math.BigDecimal;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.Currency;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.junit.jupiter.api.Test;

class RetryCheckoutCompensationServiceTest {
  private static final Instant NOW = Instant.parse("2026-12-07T10:15:30Z");
  private static final UUID SAGA = UUID.randomUUID();
  private static final UUID ORDER = UUID.randomUUID();
  private final CheckoutSagaStore store = mock(CheckoutSagaStore.class);
  private final CheckoutCommandProcessor processor = mock(CheckoutCommandProcessor.class);
  private final PublishCheckoutEvents events = mock(PublishCheckoutEvents.class);
  private final RetryCheckoutCompensationService service =
      new RetryCheckoutCompensationService(store, processor, events, clock());

  @Test
  void should_relaunch_refund_when_saga_is_stuck_and_preserve_reason() {
    when(store.loadByOrderId(ORDER))
        .thenReturn(
            Optional.of(new StoredCheckoutSaga(saga(CompensationStep.REFUND_PAYMENT), 7, NOW)));
    when(store.save(any(), eq(7))).thenReturn(8);

    var detail = service.retry(ORDER);

    assertThat(detail.progress().state()).isEqualTo(CheckoutState.REFUNDING_PAYMENT);
    assertThat(detail.progress().retries()).isZero();
    assertThat(detail.progress().failure().reason())
        .contains(CheckoutFailureReason.PAYMENT_TIMEOUT);
    assertThat(detail.progress().deadline()).contains(NOW.plusSeconds(30));
    verify(processor)
        .apply(
            any(),
            argThat(
                commands ->
                    commands.equals(List.of(new CheckoutCommand.RefundPayment(SAGA, ORDER)))),
            eq(NOW));
    verify(events)
        .publish(
            argThat(
                batch ->
                    batch.size() == 2
                        && batch.getFirst()
                            instanceof
                            com.codeja.master_acdc.ordering.domain.event.OrderCheckoutProgressed
                                first
                        && first.step()
                            == com.codeja.master_acdc.ordering.domain.checkout.CheckoutStep
                                .COMPENSATION_RELAUNCHED),
            eq(8));
  }

  @Test
  void should_relaunch_release_when_stuck_on_stock_step() {
    when(store.loadByOrderId(ORDER))
        .thenReturn(
            Optional.of(new StoredCheckoutSaga(saga(CompensationStep.RELEASE_STOCK), 4, NOW)));
    when(store.save(any(), eq(4))).thenReturn(5);

    service.retry(ORDER);

    verify(processor)
        .apply(
            any(),
            argThat(
                commands ->
                    commands.equals(List.of(new CheckoutCommand.ReleaseStock(SAGA, ORDER)))),
            eq(NOW));
  }

  @Test
  void should_reject_when_saga_is_not_stuck() {
    when(store.loadByOrderId(ORDER))
        .thenReturn(Optional.of(new StoredCheckoutSaga(completed(), 2, NOW)));

    assertThatThrownBy(() -> service.retry(ORDER))
        .isInstanceOf(CheckoutCompensationNotStuckException.class);
    verify(store, never()).save(any(), anyInt());
    verifyNoInteractions(processor, events);
  }

  @Test
  void should_reject_when_no_checkout_exists() {
    when(store.loadByOrderId(ORDER)).thenReturn(Optional.empty());
    assertThatThrownBy(() -> service.retry(ORDER)).isInstanceOf(OrderNotFoundException.class);
  }

  private static Clock clock() {
    return Clock.fixed(NOW, ZoneOffset.UTC);
  }

  private static CheckoutSaga saga(CompensationStep step) {
    var progress =
        new CheckoutProgress(
            CheckoutState.COMPENSATION_STUCK,
            Optional.empty(),
            3,
            CheckoutFailure.compensating(CheckoutFailureReason.PAYMENT_TIMEOUT, step),
            step == CompensationStep.REFUND_PAYMENT);
    return restore(progress);
  }

  private static CheckoutSaga completed() {
    return restore(
        new CheckoutProgress(
            CheckoutState.COMPLETED, Optional.empty(), 0, CheckoutFailure.none(), true));
  }

  private static CheckoutSaga restore(CheckoutProgress progress) {
    return CheckoutSaga.restore(
        new com.codeja.master_acdc.ordering.domain.checkout.CheckoutSnapshot(
            new com.codeja.master_acdc.ordering.domain.checkout.CheckoutData(
                SAGA,
                ORDER,
                List.of(new OrderLine(UUID.randomUUID(), 1)),
                new BigDecimal("25.30"),
                Currency.getInstance("COP")),
            new CheckoutPolicy(
                Duration.ofSeconds(10),
                Duration.ofSeconds(30),
                Duration.ofSeconds(30),
                Duration.ofSeconds(10),
                Duration.ofSeconds(30)),
            progress));
  }
}
