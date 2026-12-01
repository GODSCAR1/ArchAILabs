package com.codeja.master_acdc.catalog.infrastructure.adapters.in.web;

import io.swagger.v3.oas.annotations.media.Schema;
import java.util.UUID;

public record ProductSummaryResponse(
    @Schema(requiredMode = Schema.RequiredMode.REQUIRED) UUID id,
    @Schema(requiredMode = Schema.RequiredMode.REQUIRED) String name,
    @Schema(requiredMode = Schema.RequiredMode.REQUIRED) long price,
    @Schema(requiredMode = Schema.RequiredMode.REQUIRED) int stock,
    @Schema(requiredMode = Schema.RequiredMode.REQUIRED) String categoryName) {}
