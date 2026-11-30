package com.codeja.master_acdc.catalog.infrastructure.adapters.in.web;

import io.swagger.v3.oas.annotations.media.Schema;
import java.util.List;

public record ProductReviewPageResponse(
    @Schema(requiredMode = Schema.RequiredMode.REQUIRED) List<ProductReviewResponse> content,
    @Schema(requiredMode = Schema.RequiredMode.REQUIRED) int page,
    @Schema(requiredMode = Schema.RequiredMode.REQUIRED) int size,
    @Schema(requiredMode = Schema.RequiredMode.REQUIRED) long totalElements,
    @Schema(requiredMode = Schema.RequiredMode.REQUIRED) int totalPages) {}
