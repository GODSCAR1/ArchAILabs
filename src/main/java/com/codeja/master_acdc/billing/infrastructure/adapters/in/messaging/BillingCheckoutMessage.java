package com.codeja.master_acdc.billing.infrastructure.adapters.in.messaging;

import java.math.BigDecimal;
import java.util.UUID;
import org.jspecify.annotations.Nullable;

/** Sobre v1 de un comando de Facturación deserializado sin confiar en cabeceras de tipos Java. */
public record BillingCheckoutMessage(
    @Nullable UUID eventId,
    @Nullable String type,
    @Nullable Integer version,
    @Nullable String occurredAt,
    @Nullable UUID sagaId,
    @Nullable UUID orderId,
    @Nullable Payload payload) {

  record Payload(@Nullable BigDecimal total, @Nullable String currency) {}
}
