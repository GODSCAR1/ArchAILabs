package com.codeja.master_acdc.billing.application.port;

/** Caso de uso: emitir o repetir la factura simulada de una compra. */
public interface IssueInvoiceUseCase {

  /** Emite una factura nueva o repite la respuesta de una ya emitida. */
  InvoiceDetail issue(IssueInvoiceCommand command);
}
