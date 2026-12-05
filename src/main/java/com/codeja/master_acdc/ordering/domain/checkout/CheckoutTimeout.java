package com.codeja.master_acdc.ordering.domain.checkout;

import java.util.UUID;

/** Entrada de dominio que indica que venció el plazo del estado actual. */
public record CheckoutTimeout(UUID sagaId) {}
