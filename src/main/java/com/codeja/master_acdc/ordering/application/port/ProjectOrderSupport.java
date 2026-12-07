package com.codeja.master_acdc.ordering.application.port;

/** Proyecta metadatos de integración sin decidir el estado del pedido. */
public interface ProjectOrderSupport {
  void project(OrderSupportProjectionEvent event);
}
