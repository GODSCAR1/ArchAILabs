package com.codeja.master_acdc.payments.domain.model;

import java.math.BigDecimal;
import java.util.UUID;
import org.jspecify.annotations.Nullable;

/** Estado persistible del pago; agrupa los datos para no repartir el agregado en parámetros. */
public record PaymentSnapshot(
    UUID sagaId,
    UUID orderId,
    @Nullable BigDecimal total,
    @Nullable String currency,
    PaymentStatus status,
    @Nullable PaymentUnavailableReason reason,
    boolean cancelledBeforeCapture,
    boolean charged) {}
