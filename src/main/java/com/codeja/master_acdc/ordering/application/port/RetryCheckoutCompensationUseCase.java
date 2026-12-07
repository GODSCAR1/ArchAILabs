package com.codeja.master_acdc.ordering.application.port;

import java.util.UUID;

/** Relanza la compensación atascada de una compra; nunca repite reserva ni captura. */
public interface RetryCheckoutCompensationUseCase {
  CheckoutDetail retry(UUID orderId);
}
