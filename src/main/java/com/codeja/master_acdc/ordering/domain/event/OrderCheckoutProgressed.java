package com.codeja.master_acdc.ordering.domain.event;

import com.codeja.master_acdc.ordering.domain.checkout.CheckoutProgress;
import com.codeja.master_acdc.ordering.domain.checkout.CheckoutStep;
import java.time.Instant;
import java.util.UUID;

/** Paso aceptado con el progreso posterior a la decisión completa del coordinador. */
public record OrderCheckoutProgressed(
    UUID sagaId, UUID orderId, CheckoutStep step, CheckoutProgress progress, Instant occurredAt)
    implements CheckoutEvent {}
