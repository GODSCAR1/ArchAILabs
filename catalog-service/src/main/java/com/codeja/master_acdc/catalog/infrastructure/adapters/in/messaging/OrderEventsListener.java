package com.codeja.master_acdc.catalog.infrastructure.adapters.in.messaging;

import com.codeja.master_acdc.catalog.application.port.ProjectOrderEvent;
import org.springframework.kafka.annotation.KafkaListener;

/** Consumidor de los eventos de Pedidos; traduce y proyecta, sin lógica de negocio. */
public final class OrderEventsListener {
  static final String ORDER_EVENTS_TOPIC = "ordering.order-events";

  private final ProjectOrderEvent projectOrderEvent;

  public OrderEventsListener(ProjectOrderEvent projectOrderEvent) {
    this.projectOrderEvent = projectOrderEvent;
  }

  @KafkaListener(topics = ORDER_EVENTS_TOPIC)
  void onOrderEvent(OrderEventMessage message) {
    OrderEventMessageMapper.toCommand(message).ifPresent(projectOrderEvent::project);
  }
}
