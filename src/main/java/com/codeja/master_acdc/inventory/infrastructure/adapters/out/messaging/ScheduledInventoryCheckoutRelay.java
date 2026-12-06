package com.codeja.master_acdc.inventory.infrastructure.adapters.out.messaging;

import org.springframework.scheduling.annotation.Scheduled;

/** Dispara una pasada del relay de respuestas de checkout con el intervalo configurado. */
public final class ScheduledInventoryCheckoutRelay {
  private final Runnable process;

  public ScheduledInventoryCheckoutRelay(Runnable process) {
    this.process = process;
  }

  @Scheduled(
      initialDelayString = "${shop.inventory-checkout-relay.initial-delay:PT10S}",
      fixedDelayString = "${shop.inventory-checkout-relay.poll-delay:PT1S}")
  public void relay() {
    process.run();
  }
}
