package com.codeja.master_acdc.inventory.application.port;

import com.codeja.master_acdc.inventory.domain.exception.InvalidStockException;
import com.codeja.master_acdc.inventory.domain.model.StockLine;
import java.util.List;
import java.util.UUID;

/** ReleaseStock v1: liberar la reserva de la compra (compensación). */
public record ReleaseCheckoutStockCommand(UUID sagaId, UUID orderId)
    implements CheckoutStockCommand {

  public ReleaseCheckoutStockCommand {
    if (sagaId == null || orderId == null) {
      throw new InvalidStockException("saga and order are required for a release");
    }
  }

  @Override
  public List<StockLine> lines() {
    return List.of();
  }
}
