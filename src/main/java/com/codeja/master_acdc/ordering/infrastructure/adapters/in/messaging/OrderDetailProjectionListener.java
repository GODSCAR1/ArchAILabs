package com.codeja.master_acdc.ordering.infrastructure.adapters.in.messaging;

import com.codeja.master_acdc.ordering.application.port.ProjectOrderDetail;
import org.springframework.kafka.annotation.KafkaListener;

/** Proyección de detalles: consume el topic con su propio grupo de consumidores. */
public final class OrderDetailProjectionListener {
  static final String GROUP_ID = "order-detail-projector";
  static final String CONTAINER_ID = "orderDetailProjectionListener";

  private final ProjectOrderDetail projector;

  public OrderDetailProjectionListener(ProjectOrderDetail projector) {
    this.projector = projector;
  }

  @KafkaListener(id = CONTAINER_ID, topics = "ordering.order-events", groupId = GROUP_ID)
  public void onOrderEvent(OrderEventMessage message) {
    OrderProjectionEventMapper.toEvent(message).ifPresent(projector::project);
  }
}
