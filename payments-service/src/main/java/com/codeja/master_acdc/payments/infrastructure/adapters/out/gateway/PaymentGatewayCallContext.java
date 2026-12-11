package com.codeja.master_acdc.payments.infrastructure.adapters.out.gateway;

/**
 * Estado de una llamada a la pasarela: si algún intento envió la petición. Viaja como argumento
 * para no arrastrar estado entre mensajes del mismo hilo.
 */
final class PaymentGatewayCallContext {
  private boolean sent;

  void markSent() {
    sent = true;
  }

  boolean sent() {
    return sent;
  }
}
