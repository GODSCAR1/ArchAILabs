package com.codeja.master_acdc.billing.application.port;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.UUID;

/** Resultado de aplicación de una emisión: datos de la factura, nunca el agregado. */
public record InvoiceDetail(
    UUID invoiceId,
    UUID sagaId,
    UUID orderId,
    BigDecimal total,
    String currency,
    Instant issuedAt) {}
