package com.codeja.master_acdc.ordering.infrastructure.adapters.in.web;

import io.swagger.v3.oas.annotations.media.Schema;
import java.util.UUID;

record OrderSummaryResponse(
    @Schema(requiredMode = Schema.RequiredMode.REQUIRED) UUID id,
    @Schema(requiredMode = Schema.RequiredMode.REQUIRED) String customerName,
    @Schema(requiredMode = Schema.RequiredMode.REQUIRED) int lineCount,
    @Schema(requiredMode = Schema.RequiredMode.REQUIRED) int totalUnits) {}
