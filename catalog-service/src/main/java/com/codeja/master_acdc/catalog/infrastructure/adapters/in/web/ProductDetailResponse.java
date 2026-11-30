package com.codeja.master_acdc.catalog.infrastructure.adapters.in.web;

import io.swagger.v3.oas.annotations.media.Schema;
import java.util.List;
import java.util.Map;
import java.util.UUID;

public record ProductDetailResponse(
    @Schema(requiredMode = Schema.RequiredMode.REQUIRED) UUID id,
    @Schema(requiredMode = Schema.RequiredMode.REQUIRED) String sku,
    @Schema(requiredMode = Schema.RequiredMode.REQUIRED) String name,
    @Schema(requiredMode = Schema.RequiredMode.REQUIRED) long price,
    @Schema(requiredMode = Schema.RequiredMode.REQUIRED) String status,
    @Schema(requiredMode = Schema.RequiredMode.REQUIRED) CategoryResponse category,
    @Schema(requiredMode = Schema.RequiredMode.REQUIRED) int stock,
    @Schema(requiredMode = Schema.RequiredMode.REQUIRED) List<ProductVariantResponse> variants,
    @Schema(requiredMode = Schema.RequiredMode.REQUIRED) Map<String, String> attributes,
    @Schema(requiredMode = Schema.RequiredMode.REQUIRED) ProductRatingResponse rating,
    @Schema(requiredMode = Schema.RequiredMode.REQUIRED)
        List<ProductReviewResponse> recentReviews) {}
