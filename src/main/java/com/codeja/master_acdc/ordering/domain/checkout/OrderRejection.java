package com.codeja.master_acdc.ordering.domain.checkout;

import com.codeja.master_acdc.ordering.domain.exception.InvalidCheckoutException;
import java.util.UUID;

/** Identidad de la compra y motivo original de un rechazo local. */
public record OrderRejection(UUID sagaId, CheckoutFailureReason reason) {

  public OrderRejection {
    if (sagaId == null || reason == null) {
      throw new InvalidCheckoutException("order rejection data is required");
    }
  }
}
