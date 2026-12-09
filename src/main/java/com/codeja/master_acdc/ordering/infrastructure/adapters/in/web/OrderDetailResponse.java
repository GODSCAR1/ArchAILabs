package com.codeja.master_acdc.ordering.infrastructure.adapters.in.web;

import com.codeja.master_acdc.ordering.domain.model.OrderStatus;
import com.fasterxml.jackson.annotation.JsonInclude;
import io.swagger.v3.oas.annotations.media.Schema;
import java.util.List;
import java.util.UUID;

record OrderDetailResponse(
    @Schema(requiredMode = Schema.RequiredMode.REQUIRED) UUID id,
    @Schema(requiredMode = Schema.RequiredMode.REQUIRED) OrderStatus status,
    @Schema(requiredMode = Schema.RequiredMode.REQUIRED) List<DetailLine> lines,
    @Schema(requiredMode = Schema.RequiredMode.REQUIRED) boolean catalogAvailable,
    @JsonInclude(JsonInclude.Include.NON_NULL)
        @Schema(
            nullable = true,
            description = "Motivo del rechazo; solo en REJECTED y si está registrado")
        String rejectionReason) {
  record DetailLine(
      @Schema(requiredMode = Schema.RequiredMode.REQUIRED) UUID productId,
      @Schema(requiredMode = Schema.RequiredMode.REQUIRED) int quantity,
      @Schema(nullable = true) String productName) {}
}
