package com.codeja.master_acdc.billing.domain.port;

import com.codeja.master_acdc.billing.domain.event.InvoiceEvent;
import java.util.List;

/** Puerto de salida que registra las respuestas durables del participante de Facturación. */
public interface PublishInvoiceEvents {

  /** Registra una respuesta durable por cada evento recibido, sin enviarla todavía. */
  void publish(List<InvoiceEvent> events);
}
