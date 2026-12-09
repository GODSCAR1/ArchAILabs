package com.codeja.master_acdc.ordering.infrastructure.adapters.in.messaging;

import com.codeja.master_acdc.ordering.application.port.ProjectOrderDetail;
import com.codeja.master_acdc.ordering.application.port.ProjectOrderSupport;
import org.springframework.kafka.annotation.KafkaListener;

/** Proyección de detalles: consume el topic con su propio grupo de consumidores. */
public final class OrderDetailProjectionListener {
  static final String GROUP_ID = "order-detail-projector";
  static final String CONTAINER_ID = "orderDetailProjectionListener";

  private final ProjectOrderDetail projector;
  private final ProjectOrderSupport support;

  public OrderDetailProjectionListener(ProjectOrderDetail projector, ProjectOrderSupport support) {
    this.projector = projector;
    this.support = support;
  }

  @KafkaListener(id = CONTAINER_ID, topics = "ordering.order-events", groupId = GROUP_ID)
  public void onOrderEvent(OrderEventMessage message) {
    var lifecycle = OrderProjectionEventMapper.toEvent(message);
    var metadata = OrderSupportEventMapper.toEvent(message);
    metadata.ifPresent(support::project);
    lifecycle.ifPresent(projector::project);
  }
}
