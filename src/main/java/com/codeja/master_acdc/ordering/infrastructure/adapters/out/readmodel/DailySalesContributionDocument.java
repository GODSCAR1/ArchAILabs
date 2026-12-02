package com.codeja.master_acdc.ordering.infrastructure.adapters.out.readmodel;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.UUID;
import org.springframework.data.annotation.Id;

record DailySalesContributionDocument(
    @Id UUID orderId,
    int paymentVersion,
    Instant occurredAt,
    String saleDay,
    BigDecimal fixedAmount) {}
