package com.codeja.master_acdc.ordering.domain.port;

import com.codeja.master_acdc.ordering.domain.event.CheckoutEvent;
import java.util.List;

/** Publica los pasos aceptados de una operación con la versión confirmada de su SAGA. */
public interface PublishCheckoutEvents {
  void publish(List<CheckoutEvent> events, int sagaVersion);
}
