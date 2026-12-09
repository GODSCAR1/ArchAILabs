package com.codeja.master_acdc.ordering.domain.checkout;

import com.codeja.master_acdc.ordering.domain.exception.InvalidCheckoutException;
import java.util.UUID;

/** Aviso local de reintentos de factura, sin persistencia adicional. */
public record InvoiceRetryWarning(UUID sagaId, UUID orderId) {

  public InvoiceRetryWarning {
    if (sagaId == null || orderId == null) {
      throw new InvalidCheckoutException("invoice retry warning data is required");
    }
  }
}
