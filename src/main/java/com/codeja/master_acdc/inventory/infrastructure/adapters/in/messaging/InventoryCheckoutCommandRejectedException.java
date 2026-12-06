package com.codeja.master_acdc.inventory.infrastructure.adapters.in.messaging;

/** Comando de checkout inválido o no soportado: se conserva como veneno, sin reintentos. */
final class InventoryCheckoutCommandRejectedException extends RuntimeException {

  private final String code;

  InventoryCheckoutCommandRejectedException(String code) {
    super(code);
    this.code = code;
  }

  InventoryCheckoutCommandRejectedException(String code, Throwable cause) {
    super(code, cause);
    this.code = code;
  }

  String code() {
    return code;
  }
}
