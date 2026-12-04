package com.codeja.master_acdc.ordering.infrastructure.adapters.in.messaging;

import com.codeja.master_acdc.ordering.application.port.ProjectDailySales;
import org.springframework.kafka.annotation.KafkaListener;

/** Proyección de ventas diarias: consume el topic con su propio grupo de consumidores. */
public final class DailySalesProjectionListener {
  static final String GROUP_ID = "daily-sales-projector";
  static final String CONTAINER_ID = "dailySalesProjectionListener";

  private final ProjectDailySales projector;

  public DailySalesProjectionListener(ProjectDailySales projector) {
    this.projector = projector;
  }

  @KafkaListener(id = CONTAINER_ID, topics = "ordering.order-events", groupId = GROUP_ID)
  public void onOrderEvent(OrderEventMessage message) {
    OrderProjectionEventMapper.toEvent(message).ifPresent(projector::project);
  }
}
