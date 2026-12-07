package com.codeja.master_acdc.ordering.application;

import com.codeja.master_acdc.ordering.application.port.CheckoutDetail;
import com.codeja.master_acdc.ordering.application.port.RetryCheckoutCompensationUseCase;
import com.codeja.master_acdc.ordering.domain.checkout.CheckoutCommand;
import com.codeja.master_acdc.ordering.domain.checkout.CheckoutSaga;
import com.codeja.master_acdc.ordering.domain.checkout.CheckoutState;
import com.codeja.master_acdc.ordering.domain.checkout.RetryCompensation;
import com.codeja.master_acdc.ordering.domain.checkout.StoredCheckoutSaga;
import com.codeja.master_acdc.ordering.domain.exception.CheckoutCompensationNotStuckException;
import com.codeja.master_acdc.ordering.domain.exception.OrderNotFoundException;
import com.codeja.master_acdc.ordering.domain.port.CheckoutSagaStore;
import com.codeja.master_acdc.ordering.domain.port.PublishCheckoutEvents;
import java.time.Clock;
import java.util.List;
import java.util.UUID;

/** Relanza solo desde el atasco y confirma progreso, historia y comando en un commit. */
public final class RetryCheckoutCompensationService implements RetryCheckoutCompensationUseCase {
  private final CheckoutSagaStore store;
  private final CheckoutCommandProcessor processor;
  private final PublishCheckoutEvents checkoutEvents;
  private final Clock clock;

  public RetryCheckoutCompensationService(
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
  public CheckoutDetail retry(UUID orderId) {
    StoredCheckoutSaga stored =
        store.loadByOrderId(orderId).orElseThrow(() -> new OrderNotFoundException(orderId));
    CheckoutSaga saga = stored.saga();
    if (saga.state() != CheckoutState.COMPENSATION_STUCK) {
      throw new CheckoutCompensationNotStuckException("checkout compensation is not stuck");
    }
    saga.on(new RetryCompensation(saga.sagaId()), clock.instant());
    List<CheckoutCommand> commands = saga.pullCommands();
    int version = store.save(saga, stored.version());
    publish(saga, version);
    processor.apply(saga, commands, clock.instant());
    return new CheckoutDetail(saga.sagaId(), saga.orderId(), saga.snapshot().progress());
  }

  private void publish(CheckoutSaga saga, int version) {
    var events = saga.pullEvents();
    if (!events.isEmpty()) {
      checkoutEvents.publish(events, version);
    }
  }
}
