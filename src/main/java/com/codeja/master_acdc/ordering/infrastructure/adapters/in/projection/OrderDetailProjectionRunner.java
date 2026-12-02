package com.codeja.master_acdc.ordering.infrastructure.adapters.in.projection;

import com.codeja.master_acdc.ordering.application.port.OrderProjectionBatch;
import org.springframework.scheduling.annotation.Scheduled;

public final class OrderDetailProjectionRunner {
  private final OrderProjectionBatch batch;

  public OrderDetailProjectionRunner(OrderProjectionBatch batch) {
    this.batch = batch;
  }

  @Scheduled(
      fixedDelayString = "${shop.projections.poll-delay:PT1S}",
      initialDelayString = "${shop.projections.initial-delay:PT1S}")
  public void run() {
    batch.run();
  }
}
