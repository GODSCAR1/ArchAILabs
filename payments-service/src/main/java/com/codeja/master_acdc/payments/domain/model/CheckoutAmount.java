package com.codeja.master_acdc.payments.domain.model;

import java.math.BigDecimal;

/** Límites del importe fijado del checkout, compartidos sin depender del agregado. */
public final class CheckoutAmount {
  public static final BigDecimal MAX_TOTAL = new BigDecimal("99999999999999999.99");

  private CheckoutAmount() {}
}
