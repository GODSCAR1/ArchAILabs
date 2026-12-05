package com.codeja.master_acdc.ordering.domain.checkout;

import java.util.UUID;

/** Entrada administrativa que relanza el paso de compensación atascado. */
public record RetryCompensation(UUID sagaId) {}
