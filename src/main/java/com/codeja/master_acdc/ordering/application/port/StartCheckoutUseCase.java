package com.codeja.master_acdc.ordering.application.port;

/** Caso de uso que inicia una compra orquestada sobre un pedido PENDING. */
public interface StartCheckoutUseCase {

  CheckoutDetail start(StartCheckoutCommand command);
}
