package com.codeja.master_acdc.ordering.infrastructure.adapters.in.web;

import com.codeja.master_acdc.ordering.domain.model.OrderStatus;
import com.fasterxml.jackson.annotation.JsonInclude;
import io.swagger.v3.oas.annotations.media.Schema;
import java.util.List;
import java.util.UUID;

/** Cuerpo de la respuesta de creación de pedido. */
record OrderResponse(
    @Schema(requiredMode = Schema.RequiredMode.REQUIRED) UUID id,
    @Schema(requiredMode = Schema.RequiredMode.REQUIRED) OrderStatus status,
    @Schema(requiredMode = Schema.RequiredMode.REQUIRED) List<Line> lines,
    @Schema(
            requiredMode = Schema.RequiredMode.NOT_REQUIRED,
            description = "Presente y true solo cuando el importe sale del último precio conocido.")
        @JsonInclude(JsonInclude.Include.NON_DEFAULT)
        boolean pricesFromCache) {

  public record Line(
      @Schema(requiredMode = Schema.RequiredMode.REQUIRED) UUID productId,
      @Schema(requiredMode = Schema.RequiredMode.REQUIRED) int quantity) {}
}
