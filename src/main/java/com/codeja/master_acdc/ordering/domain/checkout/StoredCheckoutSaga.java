package com.codeja.master_acdc.ordering.domain.checkout;

import java.time.Instant;

/** SAGA cargada junto con la versión técnica y el instante persistido de creación. */
public record StoredCheckoutSaga(CheckoutSaga saga, int version, Instant createdAt) {}
