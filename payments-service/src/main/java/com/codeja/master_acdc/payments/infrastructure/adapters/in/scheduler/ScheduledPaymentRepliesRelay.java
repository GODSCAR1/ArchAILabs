package com.codeja.master_acdc.payments.infrastructure.adapters.in.scheduler;

import org.springframework.scheduling.annotation.Scheduled;

/** Dispara una pasada del relay del outbox de respuestas con el intervalo configurado. */
public final class ScheduledPaymentRepliesRelay {
  private final Runnable process;

  public ScheduledPaymentRepliesRelay(Runnable process) {
    this.process = process;
  }

  @Scheduled(
      initialDelayString = "${payments.checkout.relay.fixed-delay-ms:1000}",
      fixedDelayString = "${payments.checkout.relay.fixed-delay-ms:1000}")
  public void relay() {
    process.run();
  }
}
