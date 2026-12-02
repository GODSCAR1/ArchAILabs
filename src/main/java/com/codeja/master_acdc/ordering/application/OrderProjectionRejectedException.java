package com.codeja.master_acdc.ordering.application;

/** Rechazo de negocio de una proyección con un código saneado, nunca con el payload. */
public final class OrderProjectionRejectedException extends RuntimeException {
  private final String code;

  public OrderProjectionRejectedException(String code) {
    super(code);
    this.code = code;
  }

  public OrderProjectionRejectedException(String code, Throwable cause) {
    super(code, cause);
    this.code = code;
  }

  public String code() {
    return code;
  }
}
