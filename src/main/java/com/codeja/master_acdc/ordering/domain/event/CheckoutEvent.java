package com.codeja.master_acdc.ordering.domain.event;

/** Hechos del coordinador, independientes de las transiciones versionadas del pedido. */
public sealed interface CheckoutEvent permits OrderCheckoutProgressed {}
