package com.codeja.master_acdc.ordering.application;

import java.util.UUID;

/** Respuesta de una compra que no existe: anomalía que se conserva sin reintentos. */
public final class CheckoutSagaNotFoundException extends RuntimeException {

  public CheckoutSagaNotFoundException(UUID sagaId) {
    super("checkout saga not found: " + sagaId);
  }
}
