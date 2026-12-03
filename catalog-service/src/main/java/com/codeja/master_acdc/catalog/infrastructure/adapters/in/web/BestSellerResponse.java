package com.codeja.master_acdc.catalog.infrastructure.adapters.in.web;

import io.swagger.v3.oas.annotations.media.Schema;
import java.time.Instant;
import java.util.UUID;

record BestSellerResponse(
    @Schema(requiredMode = Schema.RequiredMode.REQUIRED) UUID productId,
    @Schema(requiredMode = Schema.RequiredMode.REQUIRED) long unitsSold,
    @Schema(requiredMode = Schema.RequiredMode.REQUIRED) long reserved,
    @Schema(requiredMode = Schema.RequiredMode.REQUIRED) Instant lastOrderAt) {}
