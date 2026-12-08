package com.codeja.master_acdc.billing.infrastructure.adapters.out.messaging;

import org.springframework.scheduling.annotation.Scheduled;

/** Dispara una pasada del relay de respuestas de Facturación con el intervalo configurado. */
public final class ScheduledBillingCheckoutRelay {
  private final Runnable process;

  public ScheduledBillingCheckoutRelay(Runnable process) {
    this.process = process;
  }

  @Scheduled(
      initialDelayString = "${shop.billing-checkout-relay.initial-delay:PT10S}",
      fixedDelayString = "${shop.billing-checkout-relay.poll-delay:PT1S}")
  public void relay() {
    process.run();
  }
}
