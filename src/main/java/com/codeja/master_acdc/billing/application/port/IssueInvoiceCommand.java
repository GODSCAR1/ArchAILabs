package com.codeja.master_acdc.billing.application.port;

import com.codeja.master_acdc.billing.domain.model.InvoiceIdentity;
import java.math.BigDecimal;
import java.util.UUID;

/** IssueInvoice v1: emitir la factura simulada de una compra con el importe ya fijado. */
public record IssueInvoiceCommand(UUID sagaId, UUID orderId, BigDecimal total, String currency) {

  public IssueInvoiceCommand {
    new InvoiceIdentity(sagaId, orderId, total, currency);
  }

  /** Datos de identidad ya validados que el agregado compara. */
  public InvoiceIdentity invoiceIdentity() {
    return new InvoiceIdentity(sagaId, orderId, total, currency);
  }
}
