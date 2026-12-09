package com.codeja.master_acdc.billing.domain.event;

import java.time.Instant;
import java.util.UUID;

/** Factura simulada emitida para una compra. {@code issuedAt} es la fecha original de emisión. */
public record InvoiceIssued(UUID invoiceId, UUID sagaId, Instant issuedAt) implements InvoiceEvent {

  public InvoiceIssued {
    if (invoiceId == null || sagaId == null || issuedAt == null) {
      throw new IllegalArgumentException("invoice reply requires identity and issue date");
    }
  }
}
