package com.codeja.master_acdc.billing.domain.exception;

/** Señala que una identidad de factura simulada no es válida. */
public class InvalidInvoiceException extends RuntimeException {

  public InvalidInvoiceException(String message) {
    super(message);
  }
}
