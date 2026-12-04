package com.codeja.master_acdc.ordering.infrastructure.adapters.in.messaging;

import com.codeja.master_acdc.ordering.application.port.ProjectOrderSummary;
import org.springframework.kafka.annotation.KafkaListener;

/** Proyección de resúmenes: consume el topic con su propio grupo de consumidores. */
public final class OrderSummaryProjectionListener {
  static final String GROUP_ID = "order-summary-projector";
  static final String CONTAINER_ID = "orderSummaryProjectionListener";

  private final ProjectOrderSummary projector;

  public OrderSummaryProjectionListener(ProjectOrderSummary projector) {
    this.projector = projector;
  }

  @KafkaListener(id = CONTAINER_ID, topics = "ordering.order-events", groupId = GROUP_ID)
  public void onOrderEvent(OrderEventMessage message) {
    OrderProjectionEventMapper.toEvent(message).ifPresent(projector::project);
  }
}
