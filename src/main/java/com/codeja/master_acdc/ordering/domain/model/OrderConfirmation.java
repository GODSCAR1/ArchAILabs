package com.codeja.master_acdc.ordering.domain.model;

import com.codeja.master_acdc.ordering.domain.exception.InvalidOrderException;
import java.math.BigDecimal;

/** Importe fijado y estado de origen reales de una confirmación. */
public record OrderConfirmation(BigDecimal amount, OrderStatus fromStatus) {

  private static final BigDecimal MIN = BigDecimal.ZERO;

  public OrderConfirmation {
    if (amount == null || amount.compareTo(MIN) < 0) {
      throw new InvalidOrderException("confirmation amount must not be negative");
    }
    if (fromStatus != OrderStatus.PENDING && fromStatus != OrderStatus.PAYING) {
      throw new InvalidOrderException("confirmation origin must be PENDING or PAYING");
    }
  }
}
