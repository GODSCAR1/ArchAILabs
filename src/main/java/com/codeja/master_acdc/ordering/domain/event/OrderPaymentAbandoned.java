package com.codeja.master_acdc.ordering.domain.event;

import java.time.Instant;
import java.util.UUID;

public record OrderPaymentAbandoned(UUID orderId, int aggregateVersion, Instant occurredAt)
    implements OrderEvent {}
