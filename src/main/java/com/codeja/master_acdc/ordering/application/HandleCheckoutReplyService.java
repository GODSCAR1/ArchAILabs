package com.codeja.master_acdc.ordering.application;

import com.codeja.master_acdc.ordering.application.port.HandleCheckoutReplyUseCase;
import com.codeja.master_acdc.ordering.application.port.OrderMetrics;
import com.codeja.master_acdc.ordering.domain.checkout.CheckoutCommand;
import com.codeja.master_acdc.ordering.domain.checkout.CheckoutFailureReason;
import com.codeja.master_acdc.ordering.domain.checkout.CheckoutReply;
import com.codeja.master_acdc.ordering.domain.checkout.CheckoutSaga;
import com.codeja.master_acdc.ordering.domain.checkout.CheckoutSnapshot;
import com.codeja.master_acdc.ordering.domain.checkout.CheckoutState;
import com.codeja.master_acdc.ordering.domain.checkout.StoredCheckoutSaga;
import com.codeja.master_acdc.ordering.domain.port.CheckoutSagaStore;
import com.codeja.master_acdc.ordering.domain.port.PublishCheckoutEvents;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Set;

/** Carga, aplica y confirma una respuesta de participante en una sola transacción. */
public final class HandleCheckoutReplyService implements HandleCheckoutReplyUseCase {
  private static final Set<CheckoutFailureReason> PAYMENT_REASONS =
      Set.of(
          CheckoutFailureReason.PAYMENT_DECLINED,
          CheckoutFailureReason.PAYMENT_TIMEOUT,
          CheckoutFailureReason.PAYMENT_GATEWAY_UNAVAILABLE,
          CheckoutFailureReason.PAYMENT_CAPACITY_EXCEEDED);

  private final CheckoutSagaStore store;
  private final CheckoutCommandProcessor processor;
  private final PublishCheckoutEvents checkoutEvents;
  private final Clock clock;
  private final OrderMetrics metrics;

  public HandleCheckoutReplyService(
      CheckoutSagaStore store,
      CheckoutCommandProcessor processor,
      PublishCheckoutEvents checkoutEvents,
      Clock clock,
      OrderMetrics metrics) {
    this.store = store;
    this.processor = processor;
    this.checkoutEvents = checkoutEvents;
    this.clock = clock;
    this.metrics = metrics;
  }

  @Override
  public void handle(CheckoutReply reply) {
    StoredCheckoutSaga stored =
        store
            .load(reply.sagaId())
            .orElseThrow(() -> new CheckoutSagaNotFoundException(reply.sagaId()));
    CheckoutSaga saga = stored.saga();
    CheckoutSnapshot before = saga.snapshot();
    Instant now = clock.instant();
    apply(reply, saga, now);
    List<CheckoutCommand> commands = saga.pullCommands();
    if (before.equals(saga.snapshot()) && commands.isEmpty()) {
      return;
    }
    int version = store.save(saga, stored.version());
    publish(saga, version);
    processor.apply(saga, commands, now);
    observe(stored.createdAt(), before, saga.snapshot(), now);
  }

  private void publish(CheckoutSaga saga, int version) {
    var events = saga.pullEvents();
    if (!events.isEmpty()) {
      checkoutEvents.publish(events, version);
    }
  }

  /** Observa solo transiciones confirmadas; el adaptador difiere la medición hasta el commit. */
  private void observe(
      Instant createdAt, CheckoutSnapshot before, CheckoutSnapshot after, Instant now) {
    if (captured(before, after)) {
      metrics.paid(PaymentMethod.CARD);
    }
    if (enteredFailed(before, after)) {
      after
          .progress()
          .failure()
          .reason()
          .filter(PAYMENT_REASONS::contains)
          .ifPresent(reason -> metrics.paymentRejected(PaymentMethod.CARD, reason));
    }
    if (finished(before, after)) {
      metrics.checkoutFinished(PaymentMethod.CARD, Duration.between(createdAt, now));
    }
  }

  private static boolean captured(CheckoutSnapshot before, CheckoutSnapshot after) {
    return before.progress().state() == CheckoutState.CAPTURING_PAYMENT
        && after.progress().state() == CheckoutState.ISSUING_INVOICE;
  }

  private static boolean enteredFailed(CheckoutSnapshot before, CheckoutSnapshot after) {
    return before.progress().state() != CheckoutState.FAILED
        && after.progress().state() == CheckoutState.FAILED;
  }

  private static boolean finished(CheckoutSnapshot before, CheckoutSnapshot after) {
    return !terminal(before.progress().state()) && terminal(after.progress().state());
  }

  private static boolean terminal(CheckoutState state) {
    return state == CheckoutState.COMPLETED || state == CheckoutState.FAILED;
  }

  private static void apply(CheckoutReply reply, CheckoutSaga saga, Instant now) {
    switch (reply) {
      case CheckoutReply.StockReserved reserved -> saga.on(reserved, now);
      case CheckoutReply.StockRejected rejected -> saga.on(rejected, now);
      case CheckoutReply.PaymentCaptured captured -> saga.on(captured, now);
      case CheckoutReply.PaymentDeclined declined -> saga.on(declined, now);
      case CheckoutReply.PaymentUnavailable unavailable -> saga.on(unavailable, now);
      case CheckoutReply.PaymentRefunded refunded -> saga.on(refunded, now);
      case CheckoutReply.StockReleased released -> saga.on(released, now);
      case CheckoutReply.InvoiceIssued issued -> saga.on(issued, now);
    }
  }
}
