package com.codeja.master_acdc.catalog.infrastructure.adapters.in.messaging;

import java.time.Instant;
import java.util.UUID;
import org.jspecify.annotations.Nullable;

/**
 * Sobre de integración deserializado de {@code inventory.stock-levels}. Los campos son opcionales
 * en el record para distinguir un campo ausente de un cero (ADR 0020); el mapper rechaza los nulos.
 */
public record StockLevelEventMessage(
    @Nullable UUID eventId,
    @Nullable String type,
    @Nullable Integer version,
    @Nullable Instant occurredAt,
    @Nullable UUID productId,
    @Nullable Long stockVersion,
    @Nullable Payload payload) {

  record Payload(@Nullable Integer available) {}
}
