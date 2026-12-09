package com.codeja.master_acdc.ordering.infrastructure.adapters.out.messaging;

import org.springframework.scheduling.annotation.Scheduled;

/** Dispara una pasada del relay de comandos de checkout con el intervalo configurado. */
public final class ScheduledCheckoutCommandRelay {
  private final Runnable process;

  public ScheduledCheckoutCommandRelay(Runnable process) {
    this.process = process;
  }

  @Scheduled(
      initialDelayString = "${shop.checkout-command-relay.initial-delay:PT10S}",
      fixedDelayString = "${shop.checkout-command-relay.poll-delay:PT1S}")
  public void relay() {
    process.run();
  }
}
