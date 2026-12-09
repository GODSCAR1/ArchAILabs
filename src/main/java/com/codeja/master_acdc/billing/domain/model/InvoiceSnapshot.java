package com.codeja.master_acdc.billing.domain.model;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.UUID;

/** Estado completo de una factura simulada para reconstruirla desde persistencia. */
public record InvoiceSnapshot(
    UUID invoiceId,
    UUID sagaId,
    UUID orderId,
    BigDecimal total,
    String currency,
    Instant issuedAt) {}
