package com.codeja.master_acdc.billing.domain.model;

import com.codeja.master_acdc.billing.domain.exception.InvalidInvoiceException;
import java.math.BigDecimal;
import java.util.UUID;
import java.util.regex.Pattern;

/**
 * Datos de una compra que fijan su factura simulada: identidad, pedido, importe y moneda. El
 * importe se compara por valor; {@code 25.30} y {@code 25.3000} son compatibles.
 */
public record InvoiceIdentity(UUID sagaId, UUID orderId, BigDecimal total, String currency) {
  private static final BigDecimal MAX = new BigDecimal("99999999999999999.99");
  private static final Pattern CURRENCY = Pattern.compile("^[A-Z]{3}$");

  public InvoiceIdentity {
    if (sagaId == null || orderId == null) {
      throw new InvalidInvoiceException("saga and order are required for an invoice");
    }
    if (total == null) {
      throw new InvalidInvoiceException("invoice total is required");
    }
    if (total.signum() < 0 || total.compareTo(MAX) > 0) {
      throw new InvalidInvoiceException("invoice total is outside the contract");
    }
    if (total.stripTrailingZeros().scale() > 2) {
      throw new InvalidInvoiceException("invoice total has more than two decimals");
    }
    if (currency == null || !CURRENCY.matcher(currency).matches()) {
      throw new InvalidInvoiceException("invoice currency is invalid");
    }
  }
}
