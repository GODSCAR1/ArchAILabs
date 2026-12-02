package com.codeja.master_acdc.ordering.infrastructure.adapters.in.projection;

import java.time.Instant;
import java.util.UUID;

record OrderProjectionEnvelope(
    long id,
    UUID orderId,
    int version,
    String type,
    String payload,
    Instant occurredAt,
    boolean eligible) {}
