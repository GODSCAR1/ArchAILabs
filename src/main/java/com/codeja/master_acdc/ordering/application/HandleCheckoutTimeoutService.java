package com.codeja.master_acdc.ordering.application;

import com.codeja.master_acdc.ordering.application.port.HandleCheckoutTimeoutUseCase;
import com.codeja.master_acdc.ordering.domain.checkout.CheckoutCommand;
import com.codeja.master_acdc.ordering.domain.checkout.CheckoutSaga;
import com.codeja.master_acdc.ordering.domain.checkout.CheckoutSnapshot;
import com.codeja.master_acdc.ordering.domain.checkout.CheckoutTimeout;
import com.codeja.master_acdc.ordering.domain.checkout.StoredCheckoutSaga;
import com.codeja.master_acdc.ordering.domain.port.CheckoutSagaStore;
import com.codeja.master_acdc.ordering.domain.port.PublishCheckoutEvents;
import java.time.Clock;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

/** Dispara los vencimientos: búsqueda acotada y una reclamación con su propio instante. */
public final class HandleCheckoutTimeoutService implements HandleCheckoutTimeoutUseCase {
  static final int BATCH_SIZE = 50;

  private final CheckoutSagaStore store;
  private final CheckoutCommandProcessor processor;
  private final PublishCheckoutEvents checkoutEvents;
  private final Clock clock;

  public HandleCheckoutTimeoutService(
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
  public List<UUID> findOverdue() {
    return store.findOverdue(clock.instant(), BATCH_SIZE);
  }

  @Override
  public void handle(UUID sagaId) {
    Instant now = clock.instant();
    Optional<StoredCheckoutSaga> claimed = store.loadOverdue(sagaId, now);
    if (claimed.isEmpty()) {
      return;
    }
    StoredCheckoutSaga stored = claimed.orElseThrow();
    CheckoutSaga saga = stored.saga();
    CheckoutSnapshot before = saga.snapshot();
    saga.on(new CheckoutTimeout(sagaId), now);
    List<CheckoutCommand> commands = saga.pullCommands();
    if (before.equals(saga.snapshot()) && commands.isEmpty()) {
      return;
    }
    int version = store.save(saga, stored.version());
    processor.apply(saga, commands, now);
    var events = saga.pullEvents();
    if (!events.isEmpty()) {
      checkoutEvents.publish(events, version);
    }
  }
}
