package com.codeja.master_acdc.ordering.domain.event;

public sealed interface OrderEvent
    permits OrderPlaced,
        OrderPaymentStarted,
        OrderPaymentAbandoned,
        OrderCancelled,
        OrderConfirmed,
        OrderRefunded,
        OrderRejected {}
