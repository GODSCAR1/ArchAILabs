package com.codeja.master_acdc.ordering.infrastructure.adapters.out.messaging;

import org.springframework.scheduling.annotation.Scheduled;

/** Dispara una pasada del relay del outbox con el intervalo configurado. */
public final class ScheduledOrderEventsRelay {
  private final Runnable process;

  public ScheduledOrderEventsRelay(Runnable process) {
    this.process = process;
  }

  @Scheduled(
      initialDelayString = "${shop.order-events-relay.initial-delay:PT10S}",
      fixedDelayString = "${shop.order-events-relay.poll-delay:PT1S}")
  public void relay() {
    process.run();
  }
}
