package com.codeja.master_acdc.billing.domain.exception;

import java.util.UUID;

/**
 * Señala que una compra ya facturada se repite con otro pedido, importe o moneda. La frontera de
 * mensajes lo trata como veneno de integración, no como rechazo de negocio.
 */
public class InvoiceConflictException extends RuntimeException {

  public InvoiceConflictException(UUID sagaId) {
    super("invoice identity conflict for saga: " + sagaId);
  }
}
