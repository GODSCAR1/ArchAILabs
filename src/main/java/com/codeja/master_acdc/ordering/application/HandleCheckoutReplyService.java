package com.codeja.master_acdc.ordering.application;

import com.codeja.master_acdc.ordering.application.port.HandleCheckoutReplyUseCase;
import com.codeja.master_acdc.ordering.domain.checkout.CheckoutCommand;
import com.codeja.master_acdc.ordering.domain.checkout.CheckoutReply;
import com.codeja.master_acdc.ordering.domain.checkout.CheckoutSaga;
import com.codeja.master_acdc.ordering.domain.checkout.CheckoutSnapshot;
import com.codeja.master_acdc.ordering.domain.checkout.StoredCheckoutSaga;
import com.codeja.master_acdc.ordering.domain.port.CheckoutSagaStore;
import com.codeja.master_acdc.ordering.domain.port.PublishCheckoutEvents;
import java.time.Clock;
import java.time.Instant;
import java.util.List;

/** Carga, aplica y confirma una respuesta de participante en una sola transacción. */
public final class HandleCheckoutReplyService implements HandleCheckoutReplyUseCase {
  private final CheckoutSagaStore store;
  private final CheckoutCommandProcessor processor;
  private final PublishCheckoutEvents checkoutEvents;
  private final Clock clock;

  public HandleCheckoutReplyService(
      CheckoutSagaStore store,
      CheckoutCommandProcessor processor,
      PublishCheckoutEvents checkoutEvents,
      Clock clock) {
    this.store = store;
    this.processor = processor;
    this.checkoutEvents = checkoutEvents;
    this.clock = clock;
  }

  @Override
  public void handle(CheckoutReply reply) {
    StoredCheckoutSaga stored =
        store
            .load(reply.sagaId())
            .orElseThrow(() -> new CheckoutSagaNotFoundException(reply.sagaId()));
    CheckoutSaga saga = stored.saga();
    CheckoutSnapshot before = saga.snapshot();
    apply(reply, saga, clock.instant());
    List<CheckoutCommand> commands = saga.pullCommands();
    if (before.equals(saga.snapshot()) && commands.isEmpty()) {
      return;
    }
    int version = store.save(saga, stored.version());
    publish(saga, version);
    processor.apply(saga, commands, clock.instant());
  }

  private void publish(CheckoutSaga saga, int version) {
    var events = saga.pullEvents();
    if (!events.isEmpty()) {
      checkoutEvents.publish(events, version);
    }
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
