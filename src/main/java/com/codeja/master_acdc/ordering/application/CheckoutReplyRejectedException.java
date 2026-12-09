package com.codeja.master_acdc.ordering.application;

/** Respuesta de checkout inválida o no soportada: se conserva como veneno, sin reintentos. */
public final class CheckoutReplyRejectedException extends RuntimeException {

  private final String code;

  public CheckoutReplyRejectedException(String code) {
    super(code);
    this.code = code;
  }

  public CheckoutReplyRejectedException(String code, Throwable cause) {
    super(code, cause);
    this.code = code;
  }

  public String code() {
    return code;
  }
}
