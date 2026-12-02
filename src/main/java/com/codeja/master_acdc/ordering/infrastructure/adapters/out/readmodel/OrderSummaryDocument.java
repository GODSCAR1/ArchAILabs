package com.codeja.master_acdc.ordering.infrastructure.adapters.out.readmodel;

import com.codeja.master_acdc.ordering.domain.model.OrderStatus;
import java.time.Instant;
import java.util.UUID;
import org.springframework.data.annotation.Id;

record OrderSummaryDocument(
    @Id UUID id,
    UUID customerId,
    String customerName,
    long lineCount,
    long totalUnits,
    Instant placedAt,
    OrderStatus status,
    int version,
    boolean snapshotComplete) {}
