package com.codeja.master_acdc.ordering.domain.checkout;

/** SAGA cargada junto con la versión técnica que leyó la transacción. */
public record StoredCheckoutSaga(CheckoutSaga saga, int version) {}
