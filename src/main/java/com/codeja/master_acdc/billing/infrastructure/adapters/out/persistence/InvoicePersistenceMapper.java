package com.codeja.master_acdc.billing.infrastructure.adapters.out.persistence;

import com.codeja.master_acdc.billing.domain.model.Invoice;
import com.codeja.master_acdc.billing.domain.model.InvoiceSnapshot;
import java.math.BigDecimal;
import java.time.Instant;
import java.util.UUID;

/** Conversión entre la factura simulada y su fila de {@code billing_invoice}. */
final class InvoicePersistenceMapper {

  private InvoicePersistenceMapper() {}

  record Row(
      UUID invoiceId,
      UUID sagaId,
      UUID orderId,
      BigDecimal total,
      String currency,
      Instant issuedAt) {}

  static Invoice toDomain(Row row) {
    return Invoice.restore(
        new InvoiceSnapshot(
            row.invoiceId(),
            row.sagaId(),
            row.orderId(),
            row.total(),
            row.currency(),
            row.issuedAt()));
  }

  static Row toRow(Invoice invoice) {
    return new Row(
        invoice.invoiceId(),
        invoice.sagaId(),
        invoice.orderId(),
        invoice.total(),
        invoice.currency(),
        invoice.issuedAt());
  }
}
