package com.codeja.master_acdc.ordering.domain.checkout;

/** Datos, política y progreso necesarios para reconstruir el coordinador. */
public record CheckoutSnapshot(
    CheckoutData data, CheckoutPolicy policy, CheckoutProgress progress) {}
