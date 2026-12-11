package com.codeja.master_acdc.payments.application.port;

import java.math.BigDecimal;
import org.jspecify.annotations.Nullable;

/**
 * Primer tramo de la devolución: el pago queda en devolución en curso solo si hubo un cobro que
 * devolver; si no, la respuesta ya está resuelta y no se llama a la pasarela.
 */
public record RefundStart(
    PaymentDetail detail,
    boolean needsGateway,
    @Nullable BigDecimal total,
    @Nullable String currency) {}
