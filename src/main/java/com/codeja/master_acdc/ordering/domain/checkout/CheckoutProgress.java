package com.codeja.master_acdc.ordering.domain.checkout;

import java.time.Instant;
import java.util.Optional;

/** Progreso observable de la SAGA. */
public record CheckoutProgress(
    CheckoutState state,
    Optional<Instant> deadline,
    int retries,
    CheckoutFailure failure,
    boolean paymentRequested) {}
