package com.codeja.master_acdc.inventory.application.port;

import com.codeja.master_acdc.inventory.domain.exception.InvalidStockException;
import com.codeja.master_acdc.inventory.domain.model.StockLine;
import java.util.List;
import java.util.UUID;

/** ReserveStock v1: reservar todas las líneas de la compra. */
public record ReserveCheckoutStockCommand(UUID sagaId, UUID orderId, List<StockLine> lines)
    implements CheckoutStockCommand {

  public ReserveCheckoutStockCommand {
    if (sagaId == null || orderId == null) {
      throw new InvalidStockException("saga and order are required for a reservation");
    }
    if (lines == null || lines.isEmpty()) {
      throw new InvalidStockException("reservation lines must not be empty");
    }
    lines = List.copyOf(lines);
  }
}
