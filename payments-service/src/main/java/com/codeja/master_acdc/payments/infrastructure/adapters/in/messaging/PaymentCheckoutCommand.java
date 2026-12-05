package com.codeja.master_acdc.payments.infrastructure.adapters.in.messaging;

import java.math.BigDecimal;
import java.util.UUID;
import org.jspecify.annotations.Nullable;

/** Comando contractual ya validado; el listener decide el caso de uso por su tipo. */
record PaymentCheckoutCommand(
    PaymentCheckoutType type,
    UUID sagaId,
    UUID orderId,
    @Nullable BigDecimal total,
    @Nullable String currency) {}
