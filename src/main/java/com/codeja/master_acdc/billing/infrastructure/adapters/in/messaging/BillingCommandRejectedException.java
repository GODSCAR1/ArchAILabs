package com.codeja.master_acdc.billing.infrastructure.adapters.in.messaging;

/** Comando de Facturación inválido o no soportado: se conserva como veneno, sin reintentos. */
final class BillingCommandRejectedException extends RuntimeException {

  private final String code;

  BillingCommandRejectedException(String code) {
    super(code);
    this.code = code;
  }

  BillingCommandRejectedException(String code, Throwable cause) {
    super(code, cause);
    this.code = code;
  }

  String code() {
    return code;
  }
}
