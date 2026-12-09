package com.codeja.master_acdc.ordering.domain.checkout;

import com.codeja.master_acdc.ordering.domain.exception.InvalidCheckoutException;
import java.util.UUID;

/** Aviso local de una compensación atascada, sin persistencia adicional. */
public record CompensationStuck(UUID sagaId, UUID orderId, CompensationStep step, int retries) {

  public CompensationStuck {
    if (sagaId == null || orderId == null || step == null) {
      throw new InvalidCheckoutException("compensation stuck data is required");
    }
  }
}
