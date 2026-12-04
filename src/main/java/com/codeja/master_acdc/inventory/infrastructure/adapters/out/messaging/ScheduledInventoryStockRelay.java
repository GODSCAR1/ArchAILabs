package com.codeja.master_acdc.inventory.infrastructure.adapters.out.messaging;

import org.springframework.scheduling.annotation.Scheduled;

/** Dispara una pasada del relay de saldos de Inventario con el intervalo configurado. */
public final class ScheduledInventoryStockRelay {
  private final Runnable process;

  public ScheduledInventoryStockRelay(Runnable process) {
    this.process = process;
  }

  @Scheduled(
      initialDelayString = "${shop.inventory-stock-relay.initial-delay:PT10S}",
      fixedDelayString = "${shop.inventory-stock-relay.poll-delay:PT1S}")
  public void relay() {
    process.run();
  }
}
