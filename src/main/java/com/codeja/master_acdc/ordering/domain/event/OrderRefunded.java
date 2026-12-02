package com.codeja.master_acdc.ordering.domain.event;

import com.codeja.master_acdc.ordering.domain.model.OrderStatus;
import java.time.Instant;
import java.util.UUID;

public record OrderRefunded(
    UUID orderId, int aggregateVersion, Instant occurredAt, OrderStatus fromStatus)
    implements OrderEvent {}
