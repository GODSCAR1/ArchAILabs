package com.codeja.master_acdc.ordering.application.port;

import com.codeja.master_acdc.ordering.domain.checkout.CheckoutProgress;
import java.util.UUID;

/** Identidad y progreso de una compra, sin exponer el agregado. */
public record CheckoutDetail(UUID sagaId, UUID orderId, CheckoutProgress progress) {}
