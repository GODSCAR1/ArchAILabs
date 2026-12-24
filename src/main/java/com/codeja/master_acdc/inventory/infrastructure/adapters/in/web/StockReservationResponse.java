package com.codeja.master_acdc.inventory.infrastructure.adapters.in.web;

import com.codeja.master_acdc.inventory.domain.model.ProductReservation;
import io.swagger.v3.oas.annotations.media.Schema;
import java.util.UUID;

public record StockReservationResponse(
    @Schema(requiredMode = Schema.RequiredMode.REQUIRED) UUID productId,
    @Schema(requiredMode = Schema.RequiredMode.REQUIRED) int units,
    @Schema(requiredMode = Schema.RequiredMode.REQUIRED) int available) {

  static StockReservationResponse from(ProductReservation reservation) {
    return new StockReservationResponse(
        reservation.productId(), reservation.units(), reservation.available());
  }
}
