package com.codeja.master_acdc.ordering.infrastructure.adapters.in.messaging;

import java.math.BigDecimal;
import java.util.UUID;
import org.jspecify.annotations.Nullable;

/** Sobre v1 de una respuesta de checkout, deserializado sin confiar en cabeceras de tipos Java. */
public record CheckoutReplyMessage(
    @Nullable UUID eventId,
    @Nullable String type,
    @Nullable BigDecimal version,
    @Nullable String occurredAt,
    @Nullable UUID sagaId,
    @Nullable Payload payload) {

  record Payload(@Nullable String reason, @Nullable String invoiceId, @Nullable String issuedAt) {}
}
