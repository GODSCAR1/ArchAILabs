package com.codeja.master_acdc.inventory.infrastructure.adapters.in.web;

import io.swagger.v3.oas.annotations.media.Schema;
import java.util.UUID;

public record StockReservationResponse(
    @Schema(requiredMode = Schema.RequiredMode.REQUIRED) UUID productId,
    @Schema(requiredMode = Schema.RequiredMode.REQUIRED) int units,
    @Schema(requiredMode = Schema.RequiredMode.REQUIRED) int available) {}
